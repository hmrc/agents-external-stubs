/*
 * Copyright 2026 HM Revenue & Customs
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

import play.api.Logging
import play.api.libs.json.*
import play.api.mvc.*
import uk.gov.hmrc.agentsexternalstubs.models.*
import uk.gov.hmrc.agentsexternalstubs.repository.KnownFactsRepository
import uk.gov.hmrc.agentsexternalstubs.services.*
import uk.gov.hmrc.play.bootstrap.backend.controller.BackendController

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class HipSttStubController @Inject() (
  val authenticationService: AuthenticationService,
  hipStubService: HipStubService,
  recordsService: RecordsService,
  knownFactsRepository: KnownFactsRepository,
  cc: ControllerComponents
)(using ExecutionContext)
    extends BackendController(cc) with ExternalCurrentSession with Logging {

  private def validateHeaders(using request: Request[?]): Either[Errors, Boolean] = for {
    _ <- hipStubService.validateBaseHeaders(
           request.headers.get("X-Transmitting-System"),
           request.headers.get("correlationid"),
           request.headers.get("X-Receipt-Date"),
           apiValidationErrorCode = "005"
         )
    valid <- hipStubService.validateOriginatingSystem(
               request.headers.get("X-Originating-System"),
               "MDTP-STC",
               apiValidationErrorCode = "005"
             )
  } yield valid

  private def error(code: String, text: String)(using request: Request[?]): Result = {
    logger.warn(s"STT subscription: $code - $text")
    UnprocessableEntity(Json.toJson(Errors(code, text, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString)))
      .withHeaders(correlationHeader)
  }

  private def correlationHeader(using request: Request[?]): (String, String) =
    "correlationid" -> request.headers.get("correlationid").getOrElse(UUID.randomUUID().toString)

  def createSubscription(safeId: String): Action[JsValue] = Action.async(parse.json) { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      val validation = for {
        _ <- validateHeaders
        _ <- Either.cond(safeId.nonEmpty && safeId.length <= 15, (), Errors("005", "Request could not be processed"))
        record <- SttAgentRecord
                    .fromRequest(request.body, safeId, Generator.sttId(UUID.randomUUID().toString))
                    .asEither
                    .left
                    .map(_ => Errors("005", "Request could not be processed"))
      } yield record

      validation match {
        case Left(errors)  => Future.successful(error(errors.code, errors.text))
        case Right(record) =>
          recordsService.getRecord[BusinessPartnerRecord, SafeId](SafeId(safeId), session.planetId).flatMap {
            case None                  => Future.successful(error("001", "SAFE ID does not exist"))
            case Some(businessPartner) =>
              businessPartner.agentReferenceNumber match {
                case None      => Future.successful(error("005", "Request could not be processed"))
                case Some(arn) =>
                  recordsService.getRecord[SttAgentRecord, SafeId](SafeId(safeId), session.planetId).flatMap {
                    case Some(_) => Future.successful(error("003", "Active Subscription Already Exists"))
                    case None    =>
                      for {
                        _ <- recordsService.store(record, autoFill = false, session.planetId)
                        _ <- knownFactsRepository.upsert(record.knownFacts(arn, session.planetId), session.planetId)
                      } yield Created(
                        Json.obj(
                          "success" -> Json.obj(
                            "processingDate" -> Instant.now().truncatedTo(ChronoUnit.SECONDS),
                            "stcId"          -> record.sttId
                          )
                        )
                      ).withHeaders(correlationHeader)
                  }
              }
          }
      }
    }(SessionRecordNotFound)
  }

  def getSubscription(sttId: String): Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      validateHeaders match {
        case Left(errors)                                   => Future.successful(error(errors.code, errors.text))
        case Right(_) if sttId.isEmpty || sttId.length > 15 =>
          Future.successful(error("002", "STC ID does not exist"))
        case Right(_) =>
          recordsService.getRecord[SttAgentRecord, String](sttId, session.planetId).map {
            case Some(record) => Ok(record.responseJson).withHeaders(correlationHeader)
            case None         => error("002", "STC ID does not exist")
          }
      }
    }(SessionRecordNotFound)
  }
}
