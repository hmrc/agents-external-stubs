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

package uk.gov.hmrc.agentsexternalstubs.services

import javax.inject.{Inject, Provider, Singleton}
import play.api.{Logger, Logging}
import uk.gov.hmrc.agentsexternalstubs.models.identifiers.*
import uk.gov.hmrc.agentsexternalstubs.connectors.ApiPlatformTestUserConnector
import uk.gov.hmrc.agentsexternalstubs.models.ApiPlatform.TestUser
import uk.gov.hmrc.agentsexternalstubs.models.{EnrolmentKey, Planet, User}
import uk.gov.hmrc.agentsexternalstubs.repository.DuplicateUserException
import uk.gov.hmrc.agentsexternalstubs.wiring.AppConfig
import uk.gov.hmrc.domain.{Nino, SaUtr, TaxIdentifier, Vrn}
import uk.gov.hmrc.http.HeaderCarrier

import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

@Singleton
class ExternalUserService @Inject() (
  apiPlatformTestUserConnector: ApiPlatformTestUserConnector,
  usersServiceProvider: Provider[UsersService], // a workaround to avoid a circular dependency for UsersService
  appConfig: AppConfig
) extends Logging {

  private def maybeSyncExternalUser(
    userIdentifier: TaxIdentifier,
    planetId: String
  )(using ec: ExecutionContext): Future[Option[User]] = {
    given HeaderCarrier = HeaderCarrier()
    def userFromApiPlatform(id: TaxIdentifier): Future[Option[TestUser]] = id match {
      case nino: Nino =>
        apiPlatformTestUserConnector.getIndividualUserByNino(nino.value)
      case nino: NinoWithoutSuffix =>
        apiPlatformTestUserConnector.getIndividualUserByShortNino(nino.suffixlessValue)
      case utr: Utr =>
        apiPlatformTestUserConnector.getIndividualUserBySaUtr(utr.value)
      case utr: SaUtr =>
        apiPlatformTestUserConnector.getIndividualUserBySaUtr(utr.value)
      case vrn: Vrn =>
        apiPlatformTestUserConnector
          .getOrganisationUserByVrn(vrn.value)
          .flatMap {
            case None => apiPlatformTestUserConnector.getIndividualUserByVrn(vrn.value)
            case r    => Future.successful(r)
          }
      case plrId: PlrId =>
        apiPlatformTestUserConnector.getOrganisationUserByPillar2Id(plrId.value)
      case pptRef: PptRef =>
        apiPlatformTestUserConnector.getOrganisationUserByPptRef(pptRef.value)
      case cbcId: CbcId =>
        apiPlatformTestUserConnector.getOrganisationUserByCbcId(cbcId.value)
      case _ =>
        Future.failed(
          new IllegalArgumentException(
            s"Unknown identifier $userIdentifier, expected one of: nino, utr, vrn, pillar2Id, pptRef, cbcId"
          )
        )
    }

    syncExternalUser(userFromApiPlatform(userIdentifier), userIdentifier.toString, planetId)
  }

  private def maybeSyncExternalUserByEnrolmentKey(
    enrolmentKey: EnrolmentKey,
    planetId: String
  )(using ec: ExecutionContext): Future[Option[User]] = {
    given HeaderCarrier = HeaderCarrier()

    def identifierValue(key: String): Option[String] =
      enrolmentKey.identifiers.find(_.key == key).map(_.value)

    def externalUser = enrolmentKey.service match {
      case "HMRC-TERS-ORG" =>
        identifierValue("SAUTR").fold(Future.successful(Option.empty[TestUser]))(
          apiPlatformTestUserConnector.getOrganisationUserByTrustUtr
        )
      case "HMRC-TERSNT-ORG" =>
        identifierValue("URN").fold(Future.successful(Option.empty[TestUser]))(
          apiPlatformTestUserConnector.getOrganisationUserByTrustUrn
        )
      case "HMRC-CGT-PD" =>
        identifierValue("CGTPDRef").fold(Future.successful(Option.empty[TestUser]))(
          apiPlatformTestUserConnector.getOrganisationUserByCgtPdRef
        )
      case _ => Future.successful(None)
    }

    syncExternalUser(externalUser, enrolmentKey.service, planetId)
  }

  private def syncExternalUser(
    externalUser: => Future[Option[TestUser]],
    identifierDescription: String,
    planetId: String
  )(using ec: ExecutionContext): Future[Option[User]] =

    if appConfig.syncUsersAllPlanets || planetId == Planet.DEFAULT then
      externalUser
        .flatMap {
          case None =>
            Logger(getClass).warn(s"External user definition not found for $identifierDescription.")
            Future.successful(None)
          case Some(testUser) =>
            /* TODO (maybe): We don't create the group explicitly as the logic in UsersService should take care of creating a group for us.
        By doing this we may be losing some detail (e.g. if an agent friendly name was given). Should we create the group explicitly? */
            val usersService = usersServiceProvider.get
            usersService.findByUserId(testUser.userId, planetId).flatMap {
              // already synced (e.g. a concurrent lookup got there first): don't create it again
              case Some(existing) => Future.successful(Some(existing))
              case None           =>
                usersService
                  .createUser(TestUser.asUserAndGroup(testUser)._1, planetId, Some(testUser.affinityGroup))
                  .map { user =>
                    logger.info(
                      s"External user id=name=${user.userId} ${user.name.getOrElse("")} definition successfully imported."
                    )
                    Some(user)
                  }
                  .recoverWith { case _: DuplicateUserException =>
                    // lost a race with a concurrent sync of the same user
                    usersService.findByUserId(testUser.userId, planetId).flatMap {
                      case found @ Some(_) => Future.successful(found)
                      case None            =>
                        Future.failed(
                          DuplicateUserException(
                            s"Cannot import external user ${testUser.userId}: a conflicting user (same groupId, NINO or enrolment) exists on $planetId"
                          )
                        )
                    }
                  }
            }
        }
        .recover { case NonFatal(e) =>
          Logger(getClass).error(s"External user sync failed with ${e.getMessage}")
          None
        }
    else Future.successful(None)

  def lookupExternalUser(
    userIdentifier: TaxIdentifier,
    planetId: String
  )(using ec: ExecutionContext): Future[Option[User]] =
    if appConfig.syncUsersAllPlanets || planetId == Planet.DEFAULT then maybeSyncExternalUser(userIdentifier, planetId)
    else Future.successful(None)

  def lookupExternalUserByEnrolmentKey(
    enrolmentKey: EnrolmentKey,
    planetId: String
  )(using ec: ExecutionContext): Future[Option[User]] =
    enrolmentKey.service match {
      case "HMRC-TERS-ORG" | "HMRC-TERSNT-ORG" | "HMRC-CGT-PD" =>
        maybeSyncExternalUserByEnrolmentKey(enrolmentKey, planetId)
      case _ =>
        identifierFor(enrolmentKey) match {
          case None                 => Future.successful(None)
          case Some(userIdentifier) => lookupExternalUser(userIdentifier, planetId)
        }
    }

  // try the action given in 'block'. If it returns None, do an external user sync for the given id and try again (once)
  def syncAndRetry[A](
    userIdentifier: TaxIdentifier,
    planetId: String
  )(block: () => Future[Option[A]])(using ec: ExecutionContext): Future[Option[A]] =
    block().flatMap {
      case Some(a) => Future.successful(Some(a))
      case None    =>
        for {
          _      <- lookupExternalUser(userIdentifier, planetId)
          result <- block()
        } yield result
    }

  private def identifierFor(enrolmentKey: EnrolmentKey): Option[TaxIdentifier] = enrolmentKey.service match {
    case "HMRC-NI"          => enrolmentKey.identifiers.headOption.map(i => Nino(i.value))
    case "HMRC-MTD-VAT"     => enrolmentKey.identifiers.headOption.map(i => Vrn(i.value))
    case "HMRC-PILLAR2-ORG" => enrolmentKey.identifiers.headOption.map(i => PlrId(i.value))
    case "HMRC-PPT-ORG"     => enrolmentKey.identifiers.headOption.map(i => PptRef(i.value))
    case "HMRC-CBC-ORG"     => enrolmentKey.identifiers.find(_.key == "cbcId").map(i => CbcId(i.value))
    case _                  => None
  }

}
