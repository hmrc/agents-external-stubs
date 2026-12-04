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

import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.{any, eq as eqTo}
import org.mockito.Mockito.{never, verify, when}
import org.scalatestplus.mockito.MockitoSugar.mock
import play.api.libs.json.{Reads, Writes}
import uk.gov.hmrc.agentsexternalstubs.models.*
import uk.gov.hmrc.agentsexternalstubs.repository.{KnownFactsRepository, RecordsRepository, UsersRepository}
import uk.gov.hmrc.agentsexternalstubs.support.BaseUnitSpec

import scala.concurrent.{ExecutionContext, Future, Promise}

class UserToRecordsSyncServiceSpec extends BaseUnitSpec {

  given ExecutionContext = ExecutionContext.parasitic

  private class SttFixture {
    val planetId = "stt-planet"
    val sttId = "XASTT0123456789"
    val enrolmentKey = EnrolmentKey.from("HMRC-STT-AGENT", "STTID" -> sttId)
    val user = UserGenerator
      .agent("stt-user")
      .copy(
        planetId = Some(planetId),
        assignedPrincipalEnrolments = Seq(enrolmentKey)
      )
    val group = Group(planetId, "group", AG.Agent, principalEnrolments = Seq(Enrolment.from(enrolmentKey)))
    val knownFacts =
      KnownFacts(enrolmentKey, enrolmentKey.identifiers, Seq(KnownFact("AgentReferenceNumber", "TARN1234567")))
    val knownFactsRepository = mock[KnownFactsRepository]
    val recordsRepository = mock[RecordsRepository]
    val service = new UserToRecordsSyncService(
      knownFactsRepository,
      mock[LegacyRelationshipRecordsService],
      new RecordsService(recordsRepository, mock[ExternalUserService]),
      mock[UsersRepository]
    )

    when(knownFactsRepository.findByEnrolmentKey(eqTo(enrolmentKey), eqTo(planetId))(using any[ExecutionContext]))
      .thenReturn(Future.successful(Some(knownFacts)))
    when(knownFactsRepository.upsert(any[KnownFacts], eqTo(planetId))).thenReturn(Future.unit)
    when(
      recordsRepository.findByKeys[SttAgentRecord](any[Seq[String]], eqTo(planetId), any[Option[Int]])(using
        any[RecordMetaData[SttAgentRecord]],
        any[Reads[SttAgentRecord]]
      )
    ).thenReturn(Future.successful(Seq.empty))
    when(recordsRepository.store(any[SttAgentRecord], eqTo(planetId))(using any[Writes[SttAgentRecord]]))
      .thenReturn(Future.successful("stt-record-id"))
  }

  "sync HMRC-STT-AGENT" should {
    "generate a record, preserve the known ARN and await both persistence operations" in {
      val f = new SttFixture
      val upsert = Promise[Unit]()
      when(f.knownFactsRepository.upsert(any[KnownFacts], any[String])).thenReturn(upsert.future)
      var savedId = Option.empty[String]
      val result = f.service.syncUserToRecords(
        id => { savedId = Some(id); Future.unit },
        f.user,
        f.group
      )
      result.isCompleted shouldBe false
      savedId shouldBe Some("stt-record-id")
      upsert.success(())
      result.futureValue shouldBe (())
      val captor = ArgumentCaptor.forClass(classOf[SttAgentRecord])
      verify(f.recordsRepository).store(captor.capture(), eqTo(f.planetId))(using any[Writes[SttAgentRecord]])
      captor.getValue.sttId shouldBe f.sttId
      SttAgentRecord.validate(captor.getValue).isValid shouldBe true
      verify(f.knownFactsRepository)
        .upsert(eqTo(captor.getValue.knownFacts("TARN1234567", f.planetId)), eqTo(f.planetId))
    }

    "preserve a subscription created by POST rather than replacing its JSON with generated data" in {
      val f = new SttFixture
      val existing = SttAgentRecord
        .generate("existing")
        .copy(
          sttId = f.sttId,
          contactName = "Existing contact",
          id = Some("0123456789abcdef01234567")
        )
      when(
        f.recordsRepository.findByKeys[SttAgentRecord](any[Seq[String]], eqTo(f.planetId), any[Option[Int]])(using
          any[RecordMetaData[SttAgentRecord]],
          any[Reads[SttAgentRecord]]
        )
      ).thenReturn(Future.successful(Seq(existing)))
      f.service.syncUserToRecords(_ => Future.unit, f.user, f.group).futureValue shouldBe (())
      verify(f.recordsRepository).store(eqTo(existing), eqTo(f.planetId))(using any[Writes[SttAgentRecord]])
    }

    "generate known facts when none exist" in {
      val f = new SttFixture
      when(f.knownFactsRepository.findByEnrolmentKey(any[EnrolmentKey], any[String])(using any[ExecutionContext]))
        .thenReturn(Future.successful(None))
      f.service.syncUserToRecords(_ => Future.unit, f.user, f.group).futureValue shouldBe (())
      val captor = ArgumentCaptor.forClass(classOf[KnownFacts])
      verify(f.knownFactsRepository).upsert(captor.capture(), eqTo(f.planetId))
      captor.getValue.enrolmentKey shouldBe f.enrolmentKey
      captor.getValue.getVerifierValue("AgentReferenceNumber") shouldBe Some(Generator.arn(f.user.userId).value)
    }

    "propagate failures writing STT known facts" in {
      val f = new SttFixture
      val failure = new RuntimeException("STT known facts failed")
      when(f.knownFactsRepository.upsert(any[KnownFacts], any[String])).thenReturn(Future.failed(failure))
      f.service.syncUserToRecords(_ => Future.unit, f.user, f.group).failed.futureValue shouldBe failure
    }

    "ignore STT enrolments on non-agent groups" in {
      val f = new SttFixture
      f.service
        .syncUserToRecords(_ => Future.unit, f.user, f.group.copy(affinityGroup = AG.Organisation))
        .futureValue shouldBe (())
      verify(f.recordsRepository, never()).store(any[SttAgentRecord], any[String])(using any[Writes[SttAgentRecord]])
      verify(f.knownFactsRepository, never()).upsert(any[KnownFacts], any[String])
    }
  }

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
