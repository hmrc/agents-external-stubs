/*
 * Copyright 2023 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package uk.gov.hmrc.agentsexternalstubs.controllers

import play.api.libs.json.JsValue
import play.api.mvc.{Action, AnyContent, ControllerComponents, Request}
import play.mvc.Http.HeaderNames
import uk.gov.hmrc.agentsexternalstubs.models.*
import uk.gov.hmrc.agentsexternalstubs.repository.RecordsRepository
import uk.gov.hmrc.agentsexternalstubs.services.*
import uk.gov.hmrc.agentsexternalstubs.syntax.*
import uk.gov.hmrc.play.bootstrap.backend.controller.BackendController

import javax.inject.{Inject, Singleton}
import scala.concurrent.ExecutionContext

@Singleton
class RecordsController @Inject() (
  legacyRelationshipRecordsService: LegacyRelationshipRecordsService,
  relationshipRecordsService: RelationshipRecordsService,
  recordsService: RecordsService,
  recordsRepository: RecordsRepository,
  val authenticationService: AuthenticationService,
  cc: ControllerComponents
)(using ec: ExecutionContext)
    extends BackendController(cc) with CurrentSession {

  val getRecords: Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      recordsRepository
        .findByPlanetId(session.planetId, limit = Some(1000))
        .flatMap(list => okF(list.groupBy(Record.typeOf).view.mapValues(_.map(Record.toJson))))
    }(SessionRecordNotFound)
  }

  def getRecord(recordId: String): Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      recordsRepository
        .findById[Record](recordId, session.planetId)
        .map {
          case Some(record) => ok(Record.toJson(record))
          case None         => notFound("NOT_FOUND_RECORD_ID")
        }
    }(SessionRecordNotFound)
  }

  def updateRecord(recordId: String): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      recordsRepository
        .findById[Record](recordId, session.planetId)
        .flatMap {
          case None         => notFoundF("NOT_FOUND_RECORD_ID")
          case Some(record) =>
            Record
              .fromJson(Record.typeOf(record), request.body) |> whenSuccess { payload =>
              recordsRepository
                .store(payload.withId(Some(recordId)), session.planetId)
                .map(id => Accepted.withHeaders(HeaderNames.LOCATION -> routes.RecordsController.getRecord(id).url))
            }
        }
    }(SessionRecordNotFound)
  }

  def deleteRecord(recordId: String): Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      recordsRepository
        .findById[Record](recordId, session.planetId)
        .flatMap {
          case Some(_) => recordsRepository.remove(recordId, session.planetId).map(_ => NoContent)
          case None    => notFoundF("NOT_FOUND_RECORD_ID")
        }
    }(SessionRecordNotFound)
  }

  def storeBusinessDetails(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[BusinessDetailsRecord](record =>
        recordsService
          .store(record, autoFill, session.planetId)
          .map(recordId =>
            Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))).withHeaders(
              HeaderNames.LOCATION -> routes.HipStubController.itsaTaxPayerBusinessDetails.url
            )
          )
      )
    }(SessionRecordNotFound)
  }

  def generateBusinessDetails(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      val seed = seedOpt.getOrElse(session.sessionId)
      val record = BusinessDetailsRecord.seed(seed)
      val result = if minimal then record else BusinessDetailsRecord.sanitize(seed)(record)
      okF(result, Link("create", routes.RecordsController.storeBusinessDetails(minimal).url))
    }(SessionRecordNotFound)
  }

  def storeLegacyAgent(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[LegacyAgentRecord](record =>
        legacyRelationshipRecordsService
          .store(record, autoFill, session.planetId)
          .map(recordId => Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))))
      )
    }(SessionRecordNotFound)
  }

  def generateLegacyAgent(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      val seed = seedOpt.getOrElse(session.sessionId)
      val record = LegacyAgentRecord.seed(seed)
      val result = if minimal then record else LegacyAgentRecord.sanitize(seed)(record)
      okF(result, Link("create", routes.RecordsController.storeLegacyAgent(minimal).url))
    }(SessionRecordNotFound)
  }

  def storeLegacyRelationship(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[LegacyRelationshipRecord](record =>
        legacyRelationshipRecordsService
          .store(record, autoFill, session.planetId)
          .map(recordId =>
            Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))).withHeaders(
              HeaderNames.LOCATION -> record.nino
                .map(nino => routes.DesIfStubController.getLegacyRelationshipsByNino(nino).url)
                .orElse(record.utr.map(utr => routes.DesIfStubController.getLegacyRelationshipsByUtr(utr).url))
                .getOrElse("")
            )
          )
      )
    }(SessionRecordNotFound)
  }

  def generateLegacyRelationship(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] = Action.async {
    request =>
      given Request[AnyContent] = request
      withCurrentSession { session =>
        val seed = seedOpt.getOrElse(session.sessionId)
        val record = LegacyRelationshipRecord.seed(seed)
        val result = if minimal then record else LegacyRelationshipRecord.sanitize(seed)(record)
        okF(result, Link("create", routes.RecordsController.storeLegacyRelationship(minimal).url))
      }(SessionRecordNotFound)
  }

  def storeVatCustomerInformation(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[VatCustomerInformationRecord](record =>
        recordsService
          .store(record, autoFill, session.planetId)
          .map(recordId =>
            Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url)))
              .withHeaders(
                HeaderNames.LOCATION -> routes.DesIfStubController.getVatCustomerInformation(record.vrn).url
              )
          )
      )
    }(SessionRecordNotFound)
  }

  def generateVatCustomerInformation(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] = Action.async {
    request =>
      given Request[AnyContent] = request
      withCurrentSession { session =>
        val seed = seedOpt.getOrElse(session.sessionId)
        val record = VatCustomerInformationRecord.seed(seed)
        val result = if minimal then record else VatCustomerInformationRecord.sanitize(seed)(record)
        okF(result, Link("create", routes.RecordsController.storeVatCustomerInformation(minimal).url))
      }(SessionRecordNotFound)
  }

  def storeBusinessPartnerRecord(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[BusinessPartnerRecord](record =>
        recordsService
          .store(record, autoFill, session.planetId)
          .map(recordId => Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))))
      )
    }(SessionRecordNotFound)
  }

  def generateBusinessPartnerRecord(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] = Action.async {
    request =>
      given Request[AnyContent] = request
      withCurrentSession { session =>
        val seed = seedOpt.getOrElse(session.sessionId)
        val record = BusinessPartnerRecord.seed(seed)
        val result = if minimal then record else BusinessPartnerRecord.sanitize(seed)(record)
        okF(result, Link("create", routes.RecordsController.storeBusinessPartnerRecord(minimal).url))
      }(SessionRecordNotFound)
  }

  def storeRelationship(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[RelationshipRecord](record =>
        relationshipRecordsService
          .store(record, autoFill, session.planetId)
          .map(recordId => Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))))
      )
    }(SessionRecordNotFound)
  }

  def storeEmployerAuths(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[EmployerAuths](record =>
        recordsService
          .store(record, autoFill, session.planetId)
          .map(recordId => Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))))
      )
    }(SessionRecordNotFound)
  }

  def storePPTSubscriptionDisplayRecord(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) {
    request =>
      given Request[JsValue] = request
      withCurrentSession { session =>
        withPayload[PPTSubscriptionDisplayRecord](record =>
          recordsService
            .store(record, autoFill, session.planetId)
            .map(recordId => Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))))
        )
      }(SessionRecordNotFound)
  }

  def storeCbcSubscriptionRecord(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[CbcSubscriptionRecord](record =>
        recordsService
          .store(record, autoFill, session.planetId)
          .map(recordId => Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))))
      )
    }(SessionRecordNotFound)
  }

  def storePillar2Record(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[Pillar2Record](record =>
        recordsService
          .store(record, autoFill, session.planetId)
          .map(recordId => Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))))
      )
    }(SessionRecordNotFound)
  }

  def storeSttSubscriptionRecord(autoFill: Boolean): Action[JsValue] = Action.async(parse.tolerantJson) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      withPayload[SttAgentRecord](record =>
        recordsService
          .store(record, autoFill, session.planetId)
          .map(recordId => Created(RestfulResponse(Link("self", routes.RecordsController.getRecord(recordId).url))))
      )
    }(SessionRecordNotFound)
  }

  def generateRelationship(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      val seed = seedOpt.getOrElse(session.sessionId)
      val record = RelationshipRecord.seed(seed)
      val result = if minimal then record else RelationshipRecord.sanitize(seed)(record)
      okF(result, Link("create", routes.RecordsController.storeRelationship(minimal).url))
    }(SessionRecordNotFound)
  }

  def generateEmployerAuths(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      val seed = seedOpt.getOrElse(session.sessionId)
      val record = EmployerAuths.seed(seed)
      val result = if minimal then record else EmployerAuths.sanitize(seed)(record)
      okF(result, Link("create", routes.RecordsController.storeEmployerAuths(minimal).url))
    }(SessionRecordNotFound)
  }

  def generatePPTSubscriptionDisplayRecord(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] =
    Action.async { request =>
      given Request[AnyContent] = request
      withCurrentSession { session =>
        val seed = seedOpt.getOrElse(session.sessionId)
        val record = PPTSubscriptionDisplayRecord.seed(seed)
        val result = if minimal then record else PPTSubscriptionDisplayRecord.sanitize(seed)(record)
        okF(result, Link("create", routes.RecordsController.storePPTSubscriptionDisplayRecord(minimal).url))
      }(SessionRecordNotFound)
    }

  def generateCbcSubscriptionRecord(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] =
    Action.async { request =>
      given Request[AnyContent] = request
      withCurrentSession { session =>
        val seed = seedOpt.getOrElse(session.sessionId)
        val record = CbcSubscriptionRecord.seed(seed)
        val result = if minimal then record else CbcSubscriptionRecord.sanitize(seed)(record)
        okF(result, Link("create", routes.RecordsController.storeCbcSubscriptionRecord(minimal).url))
      }(SessionRecordNotFound)
    }

  def generatePillar2Record(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] =
    Action.async { request =>
      given Request[AnyContent] = request
      withCurrentSession { session =>
        val seed = seedOpt.getOrElse(session.sessionId)
        val record = Pillar2Record.seed(seed)
        val result = if minimal then record else Pillar2Record.sanitize(seed)(record)
        okF(result, Link("create", routes.RecordsController.storePillar2Record(minimal).url))
      }(SessionRecordNotFound)
    }

  def generateSttSubscriptionRecord(seedOpt: Option[String], minimal: Boolean): Action[AnyContent] =
    Action.async { request =>
      given Request[AnyContent] = request
      withCurrentSession { session =>
        val seed = seedOpt.getOrElse(session.sessionId)
        val record = SttAgentRecord.seed(seed)
        val result = if minimal then record else SttAgentRecord.sanitize(seed)(record)
        okF(result, Link("create", routes.RecordsController.storeSttSubscriptionRecord(minimal).url))
      }(SessionRecordNotFound)
    }
}
