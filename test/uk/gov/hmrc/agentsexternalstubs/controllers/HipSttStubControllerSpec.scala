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

import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.{any, eq as eqTo}
import org.mockito.Mockito.{never, verify, when}
import org.scalatestplus.mockito.MockitoSugar.mock
import play.api.libs.json.*
import play.api.test.FakeRequest
import play.api.test.Helpers.*
import uk.gov.hmrc.agentsexternalstubs.models.*
import uk.gov.hmrc.agentsexternalstubs.repository.{KnownFactsRepository, RecordsRepository}
import uk.gov.hmrc.agentsexternalstubs.services.*
import uk.gov.hmrc.agentsexternalstubs.support.BaseUnitSpec

import scala.concurrent.{ExecutionContext, Future}

class HipSttStubControllerSpec extends BaseUnitSpec {

  given ExecutionContext = ExecutionContext.parasitic

  private val planetId = "stt-planet"
  private val safeId = "XE0000100000314"
  private val arn = "TARN1234567"
  private val sttId = "XASTT0123456789"
  private val correlationId = "f0bd1f32-de51-45cc-9b18-0520d6e3ab1a"
  private val payload = SttAgentRecord.generate("stt-test").subscriptionJson
  private val headers = Seq(
    "X-Session-ID"          -> "stt-session",
    "correlationid"         -> correlationId,
    "X-Transmitting-System" -> "HIP",
    "X-Receipt-Date"        -> "2026-12-03T12:00:00Z",
    "X-Originating-System"  -> "MDTP-STC"
  )

  private class Fixture {
    val authentication = mock[AuthenticationService]
    val records = mock[RecordsRepository]
    val knownFacts = mock[KnownFactsRepository]
    val controller = new HipSttStubController(
      authentication,
      new HipStubService,
      new RecordsService(records, mock[ExternalUserService]),
      knownFacts,
      stubControllerComponents()
    )
    val record = SttAgentRecord.fromRequest(payload, safeId, sttId).get
    val businessPartner = BusinessPartnerRecord
      .generate("stt-test")
      .withSafeId(safeId)
      .withAgentReferenceNumber(Some(arn))

    when(authentication.findBySessionId(eqTo("stt-session"))(using any[ExecutionContext]))
      .thenReturn(
        Future.successful(Some(AuthenticatedSession("stt-session", "user", "token", "GovernmentGateway", planetId)))
      )
    when(
      records.findByKeys[BusinessPartnerRecord](any[Seq[String]], eqTo(planetId), any[Option[Int]])(using
        eqTo(summon[RecordMetaData[BusinessPartnerRecord]]),
        any[Reads[BusinessPartnerRecord]]
      )
    ).thenReturn(Future.successful(Seq(businessPartner)))
    when(
      records.findByKeys[SttAgentRecord](any[Seq[String]], eqTo(planetId), any[Option[Int]])(using
        eqTo(summon[RecordMetaData[SttAgentRecord]]),
        any[Reads[SttAgentRecord]]
      )
    ).thenReturn(Future.successful(Seq.empty))
    when(records.store(any[SttAgentRecord], eqTo(planetId))(using any[Writes[SttAgentRecord]]))
      .thenReturn(Future.successful("record-id"))
    when(knownFacts.upsert(any[KnownFacts], eqTo(planetId))).thenReturn(Future.unit)

    def post(body: JsValue = payload, requestHeaders: Seq[(String, String)] = headers, id: String = safeId) =
      controller.createSubscription(id)(FakeRequest("POST", "/").withHeaders(requestHeaders*).withBody(body))

    def get(id: String = sttId, requestHeaders: Seq[(String, String)] = headers) =
      controller.getSubscription(id)(FakeRequest("GET", "/").withHeaders(requestHeaders*))
  }

  "STT subscription POST" should {
    "persist the supplied JSON and known facts and return the spec's stcId field" in {
      val f = new Fixture
      val result = f.post()
      status(result) shouldBe CREATED
      val generatedId = (contentAsJson(result) \ "success" \ "stcId").as[String]
      generatedId should fullyMatch regex "^XASTT[0-9]{10}$"
      (contentAsJson(result) \ "success").as[JsObject].keys shouldBe Set("stcId", "processingDate")
      header("correlationid", result) shouldBe Some(correlationId)
      val recordCaptor = ArgumentCaptor.forClass(classOf[SttAgentRecord])
      verify(f.records).store(recordCaptor.capture(), eqTo(planetId))(using any[Writes[SttAgentRecord]])
      recordCaptor.getValue.subscriptionJson shouldBe payload
      recordCaptor.getValue.sttId shouldBe generatedId
      recordCaptor.getValue.safeId shouldBe safeId
      verify(f.knownFacts).upsert(eqTo(recordCaptor.getValue.knownFacts(arn, planetId)), eqTo(planetId))
    }

    "return 001 when the SAFE ID does not exist" in {
      val f = new Fixture
      when(
        f.records.findByKeys[BusinessPartnerRecord](any[Seq[String]], any[String], any[Option[Int]])(using
          eqTo(summon[RecordMetaData[BusinessPartnerRecord]]),
          any[Reads[BusinessPartnerRecord]]
        )
      ).thenReturn(Future.successful(Seq.empty))
      val result = f.post()
      status(result) shouldBe UNPROCESSABLE_ENTITY
      (contentAsJson(result) \ "errors" \ "code").as[String] shouldBe "001"
    }

    "return 003 without overwriting an existing subscription" in {
      val f = new Fixture
      when(
        f.records.findByKeys[SttAgentRecord](any[Seq[String]], any[String], any[Option[Int]])(using
          eqTo(summon[RecordMetaData[SttAgentRecord]]),
          any[Reads[SttAgentRecord]]
        )
      ).thenReturn(Future.successful(Seq(f.record)))
      val result = f.post()
      status(result) shouldBe UNPROCESSABLE_ENTITY
      (contentAsJson(result) \ "errors" \ "code").as[String] shouldBe "003"
      verify(f.records, never()).store(any[SttAgentRecord], any[String])(using any[Writes[SttAgentRecord]])
      verify(f.knownFacts, never()).upsert(any[KnownFacts], any[String])
    }

    "reject malformed payloads and invalid SAFE IDs without storing records" in {
      val f = new Fixture
      Seq(payload - "email", payload + ("telephoneNumber" -> JsBoolean(false)), JsArray()).foreach { body =>
        status(f.post(body)) shouldBe UNPROCESSABLE_ENTITY
      }
      status(f.post(id = "a" * 16)) shouldBe UNPROCESSABLE_ENTITY
      verify(f.records, never()).store(any[SttAgentRecord], any[String])(using any[Writes[SttAgentRecord]])
    }

    "fail when the business partner has no ARN rather than generating an unrelated known fact" in {
      val f = new Fixture
      when(
        f.records.findByKeys[BusinessPartnerRecord](any[Seq[String]], any[String], any[Option[Int]])(using
          eqTo(summon[RecordMetaData[BusinessPartnerRecord]]),
          any[Reads[BusinessPartnerRecord]]
        )
      ).thenReturn(Future.successful(Seq(f.businessPartner.withAgentReferenceNumber(None))))
      status(f.post()) shouldBe UNPROCESSABLE_ENTITY
      verify(f.knownFacts, never()).upsert(any[KnownFacts], any[String])
    }
  }

  "STT subscription GET" should {
    "return only the spec's success fields, scoped to the current planet" in {
      val f = new Fixture
      when(
        f.records
          .findByKeys[SttAgentRecord](eqTo(Seq(SttAgentRecord.sttIdKey(sttId))), eqTo(planetId), any[Option[Int]])(using
            eqTo(summon[RecordMetaData[SttAgentRecord]]),
            any[Reads[SttAgentRecord]]
          )
      ).thenReturn(Future.successful(Seq(f.record)))
      val result = f.get()
      status(result) shouldBe OK
      val success = (contentAsJson(result) \ "success").as[JsObject]
      (success - "processingDate" - "subsValidTo") shouldBe payload
      header("correlationid", result) shouldBe Some(correlationId)
    }

    "return 002 for an unknown subscription" in {
      val f = new Fixture
      val result = f.get()
      status(result) shouldBe UNPROCESSABLE_ENTITY
      (contentAsJson(result) \ "errors" \ "code").as[String] shouldBe "002"
    }
  }

  "STT subscription headers" should
    headers.filterNot(_._1 == "X-Session-ID").foreach { (name, _) =>
      s"require a valid $name on both endpoints" in {
        val f = new Fixture
        val missing = headers.filterNot(_._1 == name)
        val invalid = missing :+ (name -> "invalid")
        Seq(missing, invalid).foreach { requestHeaders =>
          status(f.post(requestHeaders = requestHeaders)) shouldBe UNPROCESSABLE_ENTITY
          status(f.get(requestHeaders = requestHeaders)) shouldBe UNPROCESSABLE_ENTITY
        }
      }
    }
}
