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

import play.api.Logging
import play.api.libs.json.*
import play.api.mvc.*
import uk.gov.hmrc.agentsexternalstubs.controllers.DesIfStubController.GetRelationships
import uk.gov.hmrc.agentsexternalstubs.models.*
import uk.gov.hmrc.agentsexternalstubs.models.AgentKnownFactCheckResponse.{AgentSuccessResponse, ValidationErrors}
import uk.gov.hmrc.agentsexternalstubs.models.BusinessPartnerRecord.{ForeignAddress, UkAddress}
import uk.gov.hmrc.agentsexternalstubs.models.TrustDetailsResponse.getErrorResponseFor
import uk.gov.hmrc.agentsexternalstubs.models.identifiers.*
import uk.gov.hmrc.agentsexternalstubs.repository.RecordsRepository
import uk.gov.hmrc.agentsexternalstubs.services.*
import uk.gov.hmrc.domain.Vrn
import uk.gov.hmrc.play.bootstrap.backend.controller.BackendController

import java.time.temporal.ChronoUnit
import java.time.{Instant, LocalDate, LocalDateTime}
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class HipStubController @Inject() (
  hipStubService: HipStubService,
  ucrStubService: UcrStubService,
  groupsService: GroupsService,
  usersService: UsersService,
  val authenticationService: AuthenticationService,
  relationshipRecordsService: RelationshipRecordsService,
  recordsService: RecordsService,
  recordsRepository: RecordsRepository,
  cc: ControllerComponents
)(using executionContext: ExecutionContext)
    extends BackendController(cc) with ExternalCurrentSession with Logging {

  private val HMRC_TERS_ORG = "HMRC-TERS-ORG"
  private val HMRC_TERSNT_ORG = "HMRC-TERSNT-ORG"
  private val REGISTRATION_RISKING_USER_AGENT = "agent-registration-risking"
  private val MDTP_ORIGINATING_SYSTEM = "MDTP"
  private val MDTP_ASA_ORIGINATING_SYSTEM = "MDTP-ASA"
  private val MDTP_AGENT_REGISTRATION_ORIGINATING_SYSTEM = "MDTP-AgentRegistration"

  private def findGroupMaybeExt(enrolmentKey: EnrolmentKey, planetId: String): Future[Option[Group]] =
    groupsService.findByPrincipalEnrolmentKey(enrolmentKey, planetId).flatMap {
      case group @ Some(_) => Future.successful(group)
      case None            =>
        usersService
          .findByPrincipalEnrolmentKey(enrolmentKey, planetId)
          .flatMap(_ => groupsService.findByPrincipalEnrolmentKey(enrolmentKey, planetId))
    }

  def getTrustKnownFactsUTR(utr: String): Action[AnyContent] =
    getTrustKnownFacts(utr, RegexPatterns.validUtr, HMRC_TERS_ORG, "SAUTR")

  def getTrustKnownFactsURN(urn: String): Action[AnyContent] =
    getTrustKnownFacts(urn, RegexPatterns.validUrn, HMRC_TERSNT_ORG, "URN")

  private def getTrustKnownFacts(
    id: String,
    validation: RegexPatterns.Matcher,
    service: String,
    key: String
  ): Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      validation(id)
        .fold(
          _ => success(UnprocessableEntity(Json.toJson(ValidationErrors.invalidUrnOrUtr))),
          taxIdentifier => {
            val enrolmentKey = EnrolmentKey(service, Seq(Identifier(key, taxIdentifier)))
            for {
              maybeGroup     <- findGroupMaybeExt(enrolmentKey, session.planetId)
              maybeAdminUser <- maybeGroup.fold(Future.successful(Option.empty[User]))(g =>
                                  usersService.findAdminByGroupId(g.groupId, session.planetId)
                                )
            } yield (maybeGroup, maybeAdminUser) match {
              case (Some(group), Some(user)) =>
                val maybeUtr =
                  extractEnrolmentValue(HMRC_TERS_ORG)(group)
                val maybeUrn =
                  extractEnrolmentValue(HMRC_TERSNT_ORG)(group)
                val trustDetails = TrustDetailsResponse(
                  TrustDetails(
                    maybeUtr,
                    maybeUrn,
                    user.name.getOrElse(""),
                    TrustAddress(user.address),
                    "TERS"
                  )
                )
                Ok(Json.toJson(AgentSuccessResponse(trustDetails)))
              case _ => getErrorResponseFor(id)
            }
          }
        )
    }(SessionRecordNotFound)
  }

  def displayAgentRelationship: Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      val headers = for {
        _ <- hipStubService.validateBaseHeaders(
               request.headers.get("X-Transmitting-System"),
               request.headers.get("correlationid"),
               request.headers.get("X-Receipt-Date")
             )
        _ <- hipStubService.validateOriginatingSystem(
               request.headers.get("X-Originating-System"),
               MDTP_ORIGINATING_SYSTEM
             ) // Use the value required by this endpoint

      } yield true

      headers match {
        case Left(invalidHeadersResponse) =>
          Future.successful(Results.UnprocessableEntity(Json.toJson(invalidHeadersResponse)))
        case _ =>
          hipStubService.processDisplayRelationshipsQueryParameters(
            request.getQueryString("regime"),
            request.getQueryString("refNumber"),
            request.getQueryString("idType"),
            request.getQueryString("arn"),
            request.getQueryString("isAnAgent"),
            request.getQueryString("activeOnly"),
            request.getQueryString("dateFrom"),
            request.getQueryString("dateTo"),
            request.getQueryString("relationshipType"),
            request.getQueryString("authProfile")
          ) match {
            case Left(invalidQueryParametersResponse) =>
              Future.successful(Results.UnprocessableEntity(Json.toJson(invalidQueryParametersResponse)))
            case Right(relationshipRecordQuery) =>
              relationshipRecordsService
                .findByQuery(relationshipRecordQuery, session.planetId)
                .flatMap { records =>
                  records.headOption match {
                    case Some(record) =>
                      recordsService
                        .getRecordMaybeExt[BusinessPartnerRecord, Arn](Arn(record.arn), session.planetId) map {
                        case Some(businessPartnerRecord) =>
                          businessPartnerRecord.suspensionDetails match {
                            case Some(suspensionDetails) =>
                              if suspensionDetails.suspendedRegimes.contains(relationshipRecordQuery.regime) then {
                                Results.UnprocessableEntity(
                                  Json.toJson(Errors("059", s"${record.arn} is currently suspended"))
                                )
                              } else {
                                Ok(Json.toJson(convertResponseToNewFormat(GetRelationships.Response.from(records))))
                              }
                            case None =>
                              Ok(Json.toJson(convertResponseToNewFormat(GetRelationships.Response.from(records))))
                          }
                        case None =>
                          logger.error("no business partner record found")
                          Results.UnprocessableEntity(
                            Json.toJson(Errors("009", "No Relationships with activity"))
                          )
                      }
                    case None =>
                      logger.error("no relationship record(s) found")
                      Future.successful(
                        Results.UnprocessableEntity(
                          Json.toJson(Errors("009", "No Relationships with activity"))
                        )
                      )
                  }
                }
          }
      }
    }(SessionRecordNotFound)
  }

  def getAgentSubscription(arn: String): Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    def withSession(session: AuthenticatedSession): Future[Result] =
      handleGetAgentSubscription(arn, session.planetId)
    def withoutSession(ifNotFound: => Future[Result]): Future[Result] =
      planetIdFromArnGlobally(arn).flatMap {
        case Some(planetId) => handleGetAgentSubscription(arn, planetId)
        case None           => ifNotFound
      }
    if isAgentRegistrationCall then withoutSession(withCurrentSession(withSession)(SessionRecordNotFound))
    else withCurrentSession(withSession)(withoutSession(SessionRecordNotFound))
  }

  /** agent-registration-risking runs from a scheduler, so it has no session. On a shared stub the default planet nearly
    * always has a live session, which withCurrentSession would pick before the lookup by identifier; for that caller
    * the lookup goes first. Every other caller keeps the usual order.
    */
  private def isAgentRegistrationCall(using request: Request[?]): Boolean =
    request.headers.get(uk.gov.hmrc.http.HeaderNames.xSessionId).isEmpty &&
      request.headers.get(USER_AGENT).contains(REGISTRATION_RISKING_USER_AGENT)

  /** Only safe because arn and safeId are minted globally unique per test run - see
    * .claude/findings/validation-and-records.md; getRecordAnyPlanet warns otherwise.
    */
  private def planetIdFromArnGlobally(arn: String): Future[Option[String]] =
    recordsService.getRecordAnyPlanet[BusinessPartnerRecord, Arn](Arn(arn)).map(_.map(_._1))

  private def planetIdFromSafeIdGlobally(safeId: String): Future[Option[String]] =
    recordsService.getRecordAnyPlanet[BusinessPartnerRecord, SafeId](SafeId(safeId)).map(_.map(_._1))

  private def handleGetAgentSubscription(arn: String, planetId: String)(using
    request: Request[AnyContent]
  ): Future[Result] =
    val headers = for {
      _ <- hipStubService.validateBaseHeaders(
             request.headers.get("X-Transmitting-System"),
             request.headers.get("correlationid"),
             request.headers.get("X-Receipt-Date")
           )
      _ <- hipStubService.validateOriginatingSystem(
             request.headers.get("X-Originating-System"),
             MDTP_ASA_ORIGINATING_SYSTEM
           ) // Use the value required by this endpoint

    } yield true

    headers match {
      case Left(_) =>
        Future.successful(
          Results.UnprocessableEntity(
            Json.toJson(Errors("003", "Request could not be processed"))
          )
        )
      case Right(_) =>
        hipStubService.validateArn(arn) match {
          case Left(_) =>
            Future.successful(
              Results.UnprocessableEntity(
                Json.toJson(Errors("003", "Request could not be processed"))
              )
            )
          case Right(_) =>
            recordsService
              .getRecordMaybeExt[BusinessPartnerRecord, Arn](Arn(arn), planetId)
              .map {
                case Some(record) if !record.isAnASAgent =>
                  Results.UnprocessableEntity(
                    Json.toJson(Errors("006", "Subscription Data Not Found"))
                  )
                case Some(record) => Ok(Json.toJson(convertToGetAgentSubscriptionResponse(record)))
                case None         =>
                  Results.UnprocessableEntity(
                    Json.toJson(Errors("006", "Subscription Data Not Found"))
                  )
              }
              .recover { case e =>
                logger.error("Incomplete subscription", e)
                Results.InternalServerError(
                  Json.parse("""{"error":{"code":"500","message":"Internal server error","logID": "1234567890"}}""")
                )
              }
        }
    }

  private def convertToGetAgentSubscriptionResponse(record: BusinessPartnerRecord): HipAgentSubscriptionResponse = {
    val (l1, l2, l3, l4, pc, cc) = record.addressDetails match {
      case UkAddress(l1, l2, l3, l4, pc, cc)      => (l1, l2, l3, l4, Some(pc), cc)
      case ForeignAddress(l1, l2, l3, l4, pc, cc) => (l1, l2, l3, l4, pc, cc)
    }

    val regime: Option[Seq[String]] = record.suspensionDetails.map(_.suspendedRegimes) match {
      case Some(set) if set.nonEmpty => Some(set.toSeq)
      case _                         => None
    }

    HipAgentSubscriptionResponse(
      AgentSubscriptionDisplayResponse(
        processingDate = LocalDateTime.now().toString,
        utr = record.utr,
        name = record.agencyDetails.flatMap(_.agencyName).getOrElse(""),
        addr1 = l1,
        addr2 = l2,
        addr3 = l3,
        addr4 = l4,
        postcode = pc,
        country = cc,
        phone = record.agencyDetails.flatMap(_.agencyTelephone),
        email = record.agencyDetails.flatMap(_.agencyEmail).getOrElse(""),
        suspensionStatus = if record.suspensionDetails.exists(_.suspensionStatus) then "T" else "F",
        regime = regime,
        supervisoryBody = record.agencyDetails.flatMap(_.supervisoryBody),
        membershipNumber = record.agencyDetails.flatMap(_.membershipNumber),
        evidenceObjectReference = record.agencyDetails.flatMap(_.evidenceObjectReference),
        updateDetailsStatus = record.agencyDetails
          .flatMap(_.updateDetailsStatus)
          .getOrElse(throw new IllegalStateException("updateDetailsStatus is missing")),
        amlSupervisionUpdateStatus = record.agencyDetails
          .flatMap(_.amlSupervisionUpdateStatus)
          .getOrElse(throw new IllegalStateException("amlSupervisionUpdateStatus is missing")),
        directorPartnerUpdateStatus = record.agencyDetails
          .flatMap(_.directorPartnerUpdateStatus)
          .getOrElse(throw new IllegalStateException("directorPartnerUpdateStatus is missing")),
        acceptNewTermsStatus = record.agencyDetails
          .flatMap(_.acceptNewTermsStatus)
          .getOrElse(throw new IllegalStateException("acceptNewTermsStatus is missing")),
        reriskStatus = record.agencyDetails
          .flatMap(_.reriskStatus)
          .getOrElse(throw new IllegalStateException("reriskStatus is missing"))
      )
    )
  }

  def updateAgentRelationship: Action[JsValue] = Action(parse.json).async { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      val headers = for {
        _ <- hipStubService.validateBaseHeaders(
               request.headers.get("X-Transmitting-System"),
               request.headers.get("correlationid"),
               request.headers.get("X-Receipt-Date")
             )
        _ <- hipStubService.validateOriginatingSystem(
               request.headers.get("X-Originating-System"),
               MDTP_ORIGINATING_SYSTEM
             ) // Use the value required by this endpoint

      } yield true

      headers match {
        case Left(invalidHeadersResponse) =>
          Future.successful(Results.UnprocessableEntity(Json.toJson(invalidHeadersResponse)))
        case _ =>
          hipStubService.validateUpdateRelationshipPayload(request.body.as[UpdateRelationshipPayload]) match {
            case Left(invalidPayload) =>
              Future.successful(Results.UnprocessableEntity(Json.toJson(invalidPayload)))
            case Right(payload) =>
              recordsService
                .getRecordMaybeExt[BusinessPartnerRecord, Arn](Arn(payload.arn), session.planetId) flatMap {
                case Some(businessPartnerRecord) =>
                  if agentIsSuspended(businessPartnerRecord, payload.regime) then
                    Future.successful(
                      Results.UnprocessableEntity(
                        Json.toJson(Errors("059", s"${payload.arn} is currently suspended"))
                      )
                    )
                  else if payload.action == "0001" then {

                    def checkInsolvency(): Future[Boolean] = for {
                      mVatInfo <-
                        recordsService
                          .getRecordMaybeExt[VatCustomerInformationRecord, Vrn](
                            Vrn(payload.refNumber),
                            session.planetId
                          )
                      mInsolventFlag = mVatInfo.flatMap(_.approvedInformation.flatMap(_.customerDetails.isInsolvent))
                    } yield mInsolventFlag.contains(true)

                    val relationship = UpdateRelationshipPayload.toRelationshipRecord(payload)

                    def authorise(): Future[Result] = relationshipRecordsService
                      .authorise(
                        relationship,
                        session.planetId,
                        payload.isExclusiveAgent
                      )
                      .map(_ => Created(withProcessingDate).withHeaders(correlationId))

                    if payload.regime != "VATC" then authorise()
                    else
                      checkInsolvency().flatMap {
                        case true =>
                          Future.successful(
                            Results.UnprocessableEntity(
                              Json.toJson(Errors("094", "Insolvent Trader - request could not be completed"))
                            )
                          )
                        case false =>
                          relationshipRecordsService
                            .hasActiveOppositeVatProfile(relationship, session.planetId)
                            .flatMap {
                              case true =>
                                Future.successful(
                                  UnprocessableEntity(
                                    Json.toJson(hipStubService.incorrectRelationshipAuthorisationProfile)
                                  )
                                )
                              case false => authorise()
                            }
                      }

                  } else {
                    relationshipRecordsService
                      .deAuthorise(UpdateRelationshipPayload.toRelationshipRecord(payload), session.planetId)
                      .map(result =>
                        if result.nonEmpty then Created(withProcessingDate).withHeaders(correlationId)
                        else UnprocessableEntity(Json.toJson(Errors("014", "No active relationship found")))
                      )
                  }

                case None =>
                  Future.successful(
                    Results.NotFound("no business partner record found")
                  )
              }
          }
      }
    }(SessionRecordNotFound)
  }

  // HIP  API#5266 ITSA Taxpayer Business Details (previously IF API#1171).
  // Ignores parts of the API that are not relevant to our use case.
  def itsaTaxPayerBusinessDetails: Action[AnyContent] = Action.async { request =>
    given Request[AnyContent] = request
    withCurrentSession { session =>
      val headers = for {
        _ <- hipStubService.validateBaseHeaders(
               request.headers.get("X-Transmitting-System"),
               request.headers.get("correlationid"),
               request.headers.get("X-Receipt-Date")
             )
        _ <- hipStubService.validateOriginatingSystem(
               request.headers.get("X-Originating-System"),
               MDTP_ORIGINATING_SYSTEM
             ) // Use the value required by this endpoint

      } yield true

      headers match {
        case Left(invalidHeadersResponse) =>
          Future.successful(Results.UnprocessableEntity(Json.toJson(invalidHeadersResponse)))
        case _ =>
          hipStubService.validateGetITSABusinessDetailsHeaders(
            request.headers.get("X-Message-Type"),
            request.headers.get("X-Regime-Type")
          ) match {
            case Left(invalidHeadersResponse) =>
              Future.successful(Results.UnprocessableEntity(Json.toJson(invalidHeadersResponse)))
            case _ =>
              hipStubService.processItsaTaxpayerBusinessDetailsQueryParameters(
                request.getQueryString("mtdReference"),
                request.getQueryString("nino")
              ) match {
                case Left(invalidQueryParametersResponse) =>
                  Future.successful(Results.UnprocessableEntity(Json.toJson(invalidQueryParametersResponse)))
                case Right(taxIdentifier) =>
                  taxIdentifier match {
                    case n: NinoWithoutSuffix =>
                      recordsService
                        .getRecordMaybeExt[BusinessDetailsRecord, NinoWithoutSuffix](n, session.planetId)
                        .map {
                          case Some(record) =>
                            Ok(
                              ItsaTaxpayerBusinessDetailsResponse.serialise(
                                processingDate = Instant.now(),
                                taxPayerDisplayResponse = record
                              )
                            )
                          case None => UnprocessableEntity(Json.toJson(Errors("006", "Subscription data not found")))
                        }
                    case m: MtdItId =>
                      recordsService
                        .getRecord[BusinessDetailsRecord, MtdItId](m, session.planetId)
                        .map {
                          case Some(record) =>
                            Ok(
                              ItsaTaxpayerBusinessDetailsResponse.serialise(
                                processingDate = Instant.now(),
                                taxPayerDisplayResponse = record
                              )
                            )
                          case None => UnprocessableEntity(Json.toJson(Errors("006", "Subscription data not found")))
                        }

                  }
              }
          }
      }
    }(SessionRecordNotFound)
  }

  def createAgentSubscription(safeId: String): Action[JsValue] = Action(parse.json).async { request =>
    given Request[JsValue] = request
    def withSession(session: AuthenticatedSession): Future[Result] =
      handleCreateAgentSubscription(safeId, session.planetId)
    def withoutSession(ifNotFound: => Future[Result]): Future[Result] =
      planetIdFromSafeIdGlobally(safeId).flatMap {
        case Some(planetId) => handleCreateAgentSubscription(safeId, planetId)
        case None           => ifNotFound
      }
    if isAgentRegistrationCall then withoutSession(withCurrentSession(withSession)(SessionRecordNotFound))
    else withCurrentSession(withSession)(withoutSession(SessionRecordNotFound))
  }

  private def handleCreateAgentSubscription(safeId: String, planetId: String)(using
    request: Request[JsValue]
  ): Future[Result] =
    val headers = for {
      _ <- hipStubService.validateBaseHeaders(
             request.headers.get("X-Transmitting-System"),
             request.headers.get("correlationid"),
             request.headers.get("X-Receipt-Date")
           )
      _ <- hipStubService.validateOriginatingSystem(
             request.headers.get("X-Originating-System"),
             MDTP_ASA_ORIGINATING_SYSTEM
           ) // Use the value required by this endpoint

    } yield true

    headers match {
      case Left(_) =>
        Future.successful(Results.UnprocessableEntity(Json.toJson(Errors("003", "Request could not be processed"))))
      case _ =>
        RegexPatterns.validSafeId(safeId) match {
          case Left(_) =>
            Future.successful(
              Results.UnprocessableEntity(Json.toJson(Errors("003", "Request could not be processed")))
            )
          case Right(_) =>
            HipSubscribeAgentServicesPayload.validateCreateAgentSubscriptionPayload(
              request.body.as[HipSubscribeAgentServicesPayload]
            ) match {
              case Left(errors) =>
                Future.successful(Results.UnprocessableEntity(Json.toJson(errors)))
              case Right(payload) =>
                recordsService
                  .getRecordMaybeExt[BusinessPartnerRecord, SafeId](SafeId(safeId), planetId)
                  .flatMap {
                    case None =>
                      Future.successful(Results.UnprocessableEntity(Json.toJson(Errors("006", "SAFE ID Not found"))))
                    case Some(existingRecord) =>
                      if existingRecord.isAnASAgent then
                        Future.successful(
                          Results.UnprocessableEntity(
                            Json.toJson(
                              Errors(
                                "061",
                                s"BP has already a valid Agent Subscription ${existingRecord.agentReferenceNumber.get}"
                              )
                            )
                          )
                        )
                      else {
                        val recordToCreate: BusinessPartnerRecord =
                          SubscribeAgentService.toBusinessPartnerRecord(payload, existingRecord)
                        recordsService
                          .store(recordToCreate, autoFill = false, planetId)
                          .flatMap(id => recordsRepository.findById[BusinessPartnerRecord](id, planetId))
                          .map {
                            case Some(record) =>
                              Results.Created(
                                Json.toJson(
                                  HipResponse(LocalDateTime.now(), record.agentReferenceNumber.get)
                                )
                              )
                            case None =>
                              Results.InternalServerError(
                                Json.parse(
                                  """{"error":{"code":"500","message":"Internal server error","logID": "1234567890"}}"""
                                )
                              )
                          }
                      }
                  }
            }
        }
    }

  def amendAgentSubscription(arn: String): Action[JsValue] = Action(parse.json).async { request =>
    given Request[JsValue] = request
    def withSession(session: AuthenticatedSession): Future[Result] =
      handleAmendAgentSubscription(arn, session.planetId)
    def withoutSession(ifNotFound: => Future[Result]): Future[Result] =
      planetIdFromArnGlobally(arn).flatMap {
        case Some(planetId) => handleAmendAgentSubscription(arn, planetId)
        case None           => ifNotFound
      }
    if isAgentRegistrationCall then withoutSession(withCurrentSession(withSession)(SessionRecordNotFound))
    else withCurrentSession(withSession)(withoutSession(SessionRecordNotFound))
  }

  private def handleAmendAgentSubscription(arn: String, planetId: String)(using
    request: Request[JsValue]
  ): Future[Result] =
    val headers = for {
      _ <- hipStubService.validateBaseHeaders(
             request.headers.get("X-Transmitting-System"),
             request.headers.get("correlationid"),
             request.headers.get("X-Receipt-Date")
           )
      _ <- hipStubService.validateOriginatingSystem(
             request.headers.get("X-Originating-System"),
             MDTP_ASA_ORIGINATING_SYSTEM
           ) // Use the value required by this endpoint API#5792

    } yield true

    headers match {
      case Left(_) =>
        Future.successful(
          Results.UnprocessableEntity(Json.toJson(Errors("003", "Request could not be processed")))
        )
      case Right(_) =>
        RegexPatterns.validArn(arn) match {
          case Left(_) =>
            Future.successful(
              Results.UnprocessableEntity(Json.toJson(Errors("003", "Request could not be processed")))
            )
          case Right(_) =>
            HipAmendAgentSubscriptionPayload.validateAmendAgentSubscriptionPayload(
              request.body.as[HipAmendAgentSubscriptionPayload]
            ) match {
              case Left(errors) =>
                Future.successful(Results.UnprocessableEntity(Json.toJson(errors)))
              case Right(payload) =>
                if payload.isEmpty then {
                  Future.successful(
                    Results.Ok(Json.toJson(HipAmendAgentSubscriptionResponse(Instant.now())))
                  )
                } else {
                  recordsService
                    .getRecordMaybeExt[BusinessPartnerRecord, Arn](Arn(arn), planetId)
                    .flatMap {
                      case None =>
                        Future.successful(
                          Results.UnprocessableEntity(
                            Json.toJson(Errors("006", "Subscription Data Not Found"))
                          )
                        )

                      case Some(existingRecord) =>
                        if !existingRecord.isAnASAgent then {
                          Future.successful(
                            Results.UnprocessableEntity(
                              Json.toJson(Errors("002", "Incomplete subscription"))
                            )
                          )
                        } else {
                          val amendedRecord =
                            SubscribeAgentService
                              .toBusinessPartnerRecord(payload, existingRecord)

                          recordsService
                            .store(amendedRecord, autoFill = false, planetId)
                            .map { _ =>
                              Results.Ok(
                                Json.toJson(
                                  HipAmendAgentSubscriptionResponse(Instant.now())
                                )
                              )
                            }
                        }
                    }
                }
            }
        }
    }

    /** API#5987 ETMP Registration Service
      * https://admin.tax.service.gov.uk/integration-hub/apis/details/48aa1b50-b9a9-43e0-994b-586eec1b524a Notable
      * differences to the API spec:
      *   - Only accepts ITSA regime
      *   - Only accepts UTR as the idType
      *   - Does not implement the Create BPR functionality as per the API spec (when individual or org details are
      *     provided) since our current use does not require this.
      */

  def etmpRegistrationServices(idType: String, idNumber: String): Action[JsValue] = Action(parse.json).async {
    request =>
      given Request[JsValue] = request

      withCurrentSession { session =>
        val headers = for {
          _ <- hipStubService.validateBaseHeaders(
                 request.headers.get("X-Transmitting-System"),
                 request.headers.get("correlationid"),
                 request.headers.get("X-Receipt-Date"),
                 apiValidationErrorCode = "001"
               )
          _ <- hipStubService.validateOriginatingSystem(
                 request.headers.get("X-Originating-System"),
                 MDTP_ORIGINATING_SYSTEM
               ) // Use the value required by this endpoint

        } yield true

        headers match {
          case Left(invalidHeadersResponse) =>
            Future.successful(Results.UnprocessableEntity(Json.toJson(invalidHeadersResponse)))
          case Right(_) =>
            if idType == "UTR" then {
              if !RegexPatterns.validUtr(idNumber).isRight then
                Future.successful(
                  Results.UnprocessableEntity(Json.toJson(Errors("001", "Request could not be processed")))
                )
              else
                HipEtmpRegistrationServicesPayload.validateHipEtmpRegistrationServicesPayload(
                  request.body.as[HipEtmpRegistrationServicesPayload]
                ) match {
                  case Left(errors) =>
                    Future.successful(Results.UnprocessableEntity(Json.toJson(errors)))
                  case Right(_) =>
                    recordsService
                      .getRecordMaybeExt[BusinessPartnerRecord, Utr](Utr(idNumber), session.planetId)
                      .map:
                        case Some(record) =>
                          val response = Json.obj(
                            "success" -> Json.toJson(Registration.fixSchemaDifferences(Json.toJson(record)))
                          )
                          Results.Created(response)
                        case None =>
                          Results.UnprocessableEntity(Json.toJson(Errors("002", "No match found")))

                }
            } else {
              Future.successful(Results.NotImplemented(s"$idType is not supported"))
            }
        }
      }(SessionRecordNotFound)
  }

  /** UCR Customer API v2 - Search Individual By Identifier. Searches for an individual's VRNs and PAYE refs (EMPREFs)
    * by NINO or UTR. Looks up the User in the stub database and extracts identifiers from their enrolments.
    * @see
    *   https://admin.tax.service.gov.uk/api-hub/apis/details/ucr-customer-api-v2 "Search Individual By Identifier"
    */
  def ucrIndividualIdentifierSearch: Action[JsValue] = Action(parse.json).async { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      val correlationId = request.headers.get("correlationid").getOrElse(java.util.UUID.randomUUID().toString)
      val headers = for {
        _ <- hipStubService.validateBaseHeaders(
               request.headers.get("X-Transmitting-System"),
               request.headers.get("correlationid"),
               request.headers.get("X-Receipt-Date")
             )
        _ <- hipStubService.validateOriginatingSystem(
               request.headers.get("X-Originating-System"),
               MDTP_AGENT_REGISTRATION_ORIGINATING_SYSTEM
             )

      } yield true

      headers match {
        case Left(invalidHeadersResponse) =>
          Future.successful(Results.UnprocessableEntity(Json.toJson(invalidHeadersResponse)))
        case Right(_) =>
          ucrStubService.validateSystemId(request.headers.get("system-id")) match {
            case Left(errorResult) => Future.successful(errorResult)
            case Right(_)          =>
              ucrStubService.processIndividualIdentifierSearch(request.body, session.planetId, correlationId)
          }
      }
    }(SessionRecordNotFound)
  }

  /** UCR Customer API v2 - Search Organisation By Identifier. Searches for an organisation's VRNs and PAYE refs
    * (EMPREFs) by UTR. Looks up the User by CT UTR enrolment and extracts identifiers from their group's enrolments.
    * @see
    *   https://admin.tax.service.gov.uk/api-hub/apis/details/ucr-customer-api-v2 "Search Organisation By Identifier"
    */
  def ucrOrganisationIdentifierSearch: Action[JsValue] = Action(parse.json).async { request =>
    given Request[JsValue] = request
    withCurrentSession { session =>
      val correlationId = request.headers.get("correlationid").getOrElse(java.util.UUID.randomUUID().toString)
      val headers = for {
        _ <- hipStubService.validateBaseHeaders(
               request.headers.get("X-Transmitting-System"),
               request.headers.get("correlationid"),
               request.headers.get("X-Receipt-Date")
             )
        _ <- hipStubService.validateOriginatingSystem(
               request.headers.get("X-Originating-System"),
               MDTP_AGENT_REGISTRATION_ORIGINATING_SYSTEM
             )

      } yield true

      headers match {
        case Left(invalidHeadersResponse) =>
          Future.successful(Results.UnprocessableEntity(Json.toJson(invalidHeadersResponse)))
        case Right(_) =>
          ucrStubService.validateSystemId(request.headers.get("system-id")) match {
            case Left(errorResult) => Future.successful(errorResult)
            case Right(_)          =>
              ucrStubService.processOrganisationIdentifierSearch(request.body, session.planetId, correlationId)
          }
      }
    }(SessionRecordNotFound)
  }

  private def agentIsSuspended(businessPartnerRecord: BusinessPartnerRecord, regime: String): Boolean =
    businessPartnerRecord.suspensionDetails.fold(false)(_.suspendedRegimes.contains(regime))

  private val withProcessingDate = Json.parse(s"""{"success":{"processingDate": "${LocalDateTime.now()}"}}""")
  private def correlationId(using request: Request[?]): (String, String) =
    "correlationId" -> request.headers.get("correlationid").get

  // TODO this can be removed and the underlying models refactored once the test packs have moved over to the new endpoint
  private def convertResponseToNewFormat(response: GetRelationships.Response): AgentRelationshipDisplayResponse =
    AgentRelationshipDisplayResponse(
      processingDate = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString,
      relationshipDisplayResponse = response.relationship.map(relationship =>
        RelationshipDisplayResponse(
          refNumber = relationship.referenceNumber,
          arn = relationship.agentReferenceNumber,
          individual = relationship.individual,
          organisation = relationship.organisation,
          dateFrom = relationship.dateFrom,
          dateTo = relationship.dateTo.getOrElse(LocalDate.parse("9999-12-31")),
          contractAccountCategory = relationship.contractAccountCategory,
          activity = relationship.activity,
          relationshipType = relationship.relationshipType,
          authProfile = relationship.authProfile
        )
      )
    )

  private def extractEnrolmentValue(serviceKey: String)(record: Group) =
    record.principalEnrolments
      .find(_.key == serviceKey)
      .flatMap(_.toEnrolmentKeyTag)
      .map(_.split('~').takeRight(1).mkString)

}

object Registration {

  def fixSchemaDifferences(value: JsValue): JsValue = value match {
    case obj: JsObject =>
      (obj \ "addressDetails").asOpt[JsObject] match {
        case Some(address) => obj.-("addressDetails").+("address" -> address)
        case None          => obj
      }
    case other => other
  }

}
