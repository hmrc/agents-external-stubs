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

package uk.gov.hmrc.agentsexternalstubs.models

import play.api.libs.json.*
import uk.gov.hmrc.agentsexternalstubs.support.BaseUnitSpec

import java.time.Instant

class SttAgentRecordSpec extends BaseUnitSpec {

  private val sttId = "XASTT0123456789"
  private val safeId = "XE0000100000314"
  private val payload = Json.obj(
    "contactName"     -> "John Mill",
    "addressLine1"    -> "350 But Close",
    "postcode"        -> "SE10 7KGT",
    "countryCode"     -> "GB",
    "telephoneNumber" -> "02081129921",
    "email"           -> "jdoe@example.com"
  )

  private def read(json: JsValue): JsResult[SttAgentRecord] = SttAgentRecord.fromRequest(json, safeId, sttId)

  "SttAgentRecord" should {
    "read the flat subscription payload and retain all supplied fields" in {
      val full = payload ++ Json.obj(
        "addressLine2" -> "Greenwich",
        "addressLine3" -> "London",
        "mobileNumber" -> "07988211282"
      )
      val record = read(full).get
      record.sttId shouldBe sttId
      record.safeId shouldBe safeId
      record.subscriptionJson shouldBe full
      val success = (record.responseJson \ "success").as[JsObject]
      (success - "subsValidTo" - "processingDate") shouldBe full
      (success \ "subsValidTo").as[String] shouldBe "9999-12-31"
      Instant.parse((success \ "processingDate").as[String]).getNano shouldBe 0
    }

    "round-trip through the polymorphic record format" in {
      val record = read(payload).get.withId(Some("0123456789abcdef01234567"))
      val json = Record.writes.writes(record) + (Record.TYPE -> JsString("SttAgentRecord"))
      Record.reads.reads(json).get shouldBe record
      Record.fromJson("SttAgentRecord", Record.toJson(record)).get shouldBe record
    }

    "generate valid records for different seeds" in
      (1 to 50).foreach { seed =>
        SttAgentRecord.validate(SttAgentRecord.generate(seed.toString)).isValid shouldBe true
      }

    "construct the STT enrolment known facts" in {
      val knownFacts = read(payload).get.knownFacts("TARN1234567", "planet")
      knownFacts.enrolmentKey shouldBe EnrolmentKey.from("HMRC-STT-AGENT", "STTID" -> sttId)
      knownFacts.identifiers shouldBe Seq(Identifier("STTID", sttId))
      knownFacts.getVerifierValue("AgentReferenceNumber") shouldBe Some("TARN1234567")
      KnownFacts.validate(knownFacts).isValid shouldBe true
    }

    Seq(
      "contactName"     -> 40,
      "addressLine1"    -> 60,
      "addressLine2"    -> 40,
      "addressLine3"    -> 40,
      "postcode"        -> 10,
      "telephoneNumber" -> 24,
      "mobileNumber"    -> 24
    ).foreach { (field, maximum) =>
      s"validate the exact length limits for $field" in {
        read(payload + (field -> JsString("a" * maximum))).isSuccess shouldBe true
        read(payload + (field -> JsString("a" * (maximum + 1)))).isError shouldBe true
        read(payload + (field -> JsString(""))).isError shouldBe true
      }
    }

    Seq("contactName", "addressLine1", "postcode", "countryCode", "telephoneNumber", "email").foreach { field =>
      s"reject a missing or wrongly typed $field" in {
        read(payload - field).isError shouldBe true
        read(payload + (field -> JsNumber(1))).isError shouldBe true
      }
    }

    "validate email length and syntax" in {
      val maximum = ("a" * 126) + "@x.com"
      read(payload + ("email" -> JsString(maximum))).isSuccess shouldBe true
      read(payload + ("email" -> JsString("a" + maximum))).isError shouldBe true
      Seq("", "invalid", "a@@b.com", "a b@example.com").foreach { email =>
        read(payload + ("email" -> JsString(email))).isError shouldBe true
      }
    }

    "reject invalid country codes, extra fields and non-object payloads" in {
      Seq("UK", "gb", "XX", "").foreach { code =>
        read(payload + ("countryCode" -> JsString(code))).isError shouldBe true
      }
      read(payload + ("sttId" -> JsString(sttId))).isError shouldBe true
      read(payload + ("unexpected" -> JsBoolean(true))).isError shouldBe true
      read(JsArray()).isError shouldBe true
    }
  }
}
