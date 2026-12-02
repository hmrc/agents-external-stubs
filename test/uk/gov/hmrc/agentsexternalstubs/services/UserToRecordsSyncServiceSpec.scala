/*
 * Copyright 2025 HM Revenue & Customs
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

import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.{never, verify, when}
import org.scalatestplus.mockito.MockitoSugar.mock
import play.api.libs.json.Writes
import uk.gov.hmrc.agentsexternalstubs.models.*
import uk.gov.hmrc.agentsexternalstubs.repository.{KnownFactsRepository, RecordsRepository, UsersRepository}
import uk.gov.hmrc.agentsexternalstubs.support.BaseUnitSpec

import scala.concurrent.{ExecutionContext, Future, Promise}

class UserToRecordsSyncServiceSpec extends BaseUnitSpec {

  given ExecutionContext = ExecutionContext.parasitic

  Seq(
    EnrolmentKey("HMRC-CBC-ORG", Seq(Identifier("UTR", "4478078113"), Identifier("cbcId", "XACBC4940653845"))),
    EnrolmentKey("HMRC-CBC-NONUK-ORG", Seq(Identifier("cbcId", "XACBC4940653849")))
  ).foreach { enrolmentKey =>
    s"sync ${enrolmentKey.service}" should {
      "wait for the known-facts update before saving the subscription record" in {
        val knownFactsRepository = mock[KnownFactsRepository]
        val recordsRepository = mock[RecordsRepository]
        val recordsService = new RecordsService(recordsRepository, mock[ExternalUserService])
        val service = new UserToRecordsSyncService(
          knownFactsRepository,
          mock[LegacyRelationshipRecordsService],
          recordsService,
          mock[UsersRepository]
        )
        val planetId = "test-planet"
        val user = UserGenerator
          .organisation("cbc-user")
          .copy(planetId = Some(planetId), assignedPrincipalEnrolments = Seq(enrolmentKey))
        val group = Group(planetId, "group", AG.Organisation, principalEnrolments = Seq(Enrolment.from(enrolmentKey)))
        val knownFacts = KnownFacts(enrolmentKey, enrolmentKey.identifiers, Seq.empty, Some(planetId))
        val upsert = Promise[Unit]()

        when(knownFactsRepository.findByEnrolmentKey(any[EnrolmentKey], any[String])(using any[ExecutionContext]))
          .thenReturn(Future.successful(Some(knownFacts)))
        when(knownFactsRepository.upsert(any[KnownFacts], any[String])).thenReturn(upsert.future)
        when(recordsRepository.store(any[CbcSubscriptionRecord], any[String])(using any[Writes[CbcSubscriptionRecord]]))
          .thenReturn(Future.successful("record-id"))

        val sync = service.syncUserToRecords(_ => Future.unit, user, group)
        sync.isCompleted shouldBe false
        verify(recordsRepository, never())
          .store(any[CbcSubscriptionRecord], any[String])(using any[Writes[CbcSubscriptionRecord]])

        upsert.success(())
        sync.futureValue shouldBe (())
      }

      "propagate failures from the known-facts update" in {
        val knownFactsRepository = mock[KnownFactsRepository]
        val recordsService = new RecordsService(mock[RecordsRepository], mock[ExternalUserService])
        val service = new UserToRecordsSyncService(
          knownFactsRepository,
          mock[LegacyRelationshipRecordsService],
          recordsService,
          mock[UsersRepository]
        )
        val planetId = "test-planet"
        val user = UserGenerator
          .organisation("cbc-user")
          .copy(planetId = Some(planetId), assignedPrincipalEnrolments = Seq(enrolmentKey))
        val group = Group(planetId, "group", AG.Organisation, principalEnrolments = Seq(Enrolment.from(enrolmentKey)))
        val knownFacts = KnownFacts(enrolmentKey, enrolmentKey.identifiers, Seq.empty, Some(planetId))
        val failure = new RuntimeException("known-facts update failed")

        when(knownFactsRepository.findByEnrolmentKey(any[EnrolmentKey], any[String])(using any[ExecutionContext]))
          .thenReturn(Future.successful(Some(knownFacts)))
        when(knownFactsRepository.upsert(any[KnownFacts], any[String])).thenReturn(Future.failed(failure))

        service.syncUserToRecords(_ => Future.unit, user, group).failed.futureValue shouldBe failure
      }
    }
  }
}
