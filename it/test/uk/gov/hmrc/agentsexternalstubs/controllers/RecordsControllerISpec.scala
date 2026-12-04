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

package uk.gov.hmrc.agentsexternalstubs.controllers

import play.api.libs.json.{JsArray, JsObject, Json}
import play.api.libs.ws.WSClient
import play.mvc.Http.HeaderNames
import uk.gov.hmrc.agentsexternalstubs.models.{AuthenticatedSession, BusinessDetailsRecord, Record, SttAgentRecord}
import uk.gov.hmrc.agentsexternalstubs.stubs.TestStubs
import uk.gov.hmrc.agentsexternalstubs.support.*

class RecordsControllerISpec extends ServerBaseISpec with TestRequests with TestStubs with ExampleDesPayloads {

  lazy val wsClient: WSClient = app.injector.instanceOf[WSClient]

  "RecordsController" when {

    "GET /agents-external-stubs/records" should {
      "respond 200 with a list of records" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val createResult1 = Records.createBusinessDetails(Json.parse(validBusinessDetailsPayload))
        createResult1 should haveStatus(201)
        val createResult2 = Records.createVatCustomerInformation(Json.parse(validVatCustomerInformationPayload))
        createResult2 should haveStatus(201)
        val createResult3 = Records.createLegacyAgent(Json.parse(validLegacyAgentPayload))
        createResult3 should haveStatus(201)
        val createResult4 = Records.createLegacyRelationship(Json.parse(validLegacyRelationshipPayload))
        createResult4 should haveStatus(201)
        val createResult5 = Records.createBusinessPartnerRecord(Json.parse(validBusinessPartnerRecordPayload))
        createResult5 should haveStatus(201)
        val createResult6 = Records.createRelationship(Json.parse(validRelationshipPayload))
        createResult6 should haveStatus(201)
        val createResult7 = Records.createPPTSubscriptionDisplayRecord(Json.parse(validPPTSubscriptionDisplayPayload))
        createResult7 should haveStatus(201)

        val result = Records.getRecords()
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[JsArray]("VatCustomerInformationRecord") and
            haveProperty[JsArray]("BusinessDetailsRecord") and
            haveProperty[JsArray]("LegacyRelationshipRecord") and
            haveProperty[JsArray]("LegacyAgentRecord") and
            haveProperty[JsArray]("BusinessPartnerRecord") and
            haveProperty[JsArray]("RelationshipRecord") and
            haveProperty[JsArray]("PPTSubscriptionDisplayRecord")
        )
      }
    }

    "GET /agents-external-stubs/records/:recordId" should {
      "respond 200 with a record" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val createResult1 = Records.createBusinessDetails(Json.parse(validBusinessDetailsPayload))
        createResult1 should haveStatus(201)
        val createResult2 = Records.createVatCustomerInformation(Json.parse(validVatCustomerInformationPayload))
        createResult2 should haveStatus(201)
        val createResult3 = Records.createLegacyAgent(Json.parse(validLegacyAgentPayload))
        createResult3 should haveStatus(201)
        val createResult4 = Records.createLegacyRelationship(Json.parse(validLegacyRelationshipPayload))
        createResult4 should haveStatus(201)

        val result1 = get(createResult1.json.as[Links].rel("self").getOrElse(fail()))
        result1 should haveStatus(200)
        result1.json.asOpt[BusinessDetailsRecord] shouldBe defined
        val result2 = get(createResult2.json.as[Links].rel("self").getOrElse(fail()))
        result2 should haveStatus(200)
        val result3 = get(createResult3.json.as[Links].rel("self").getOrElse(fail()))
        result3 should haveStatus(200)
        val result4 = get(createResult4.json.as[Links].rel("self").getOrElse(fail()))
        result4 should haveStatus(200)
      }
    }

    "PUT /agents-external-stubs/records/:recordId" should {
      "update a record and return 202" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val createResult1 = Records.createBusinessDetails(Json.parse(validBusinessDetailsPayload))
        createResult1 should haveStatus(201)
        val getResult1 = get(createResult1.json.as[Links].rel("self").getOrElse(fail()))
        getResult1 should haveStatus(200)

        val record = getResult1.json
          .as[BusinessDetailsRecord]
          .modifyMtdId { case s => s.reverse }

        val result = Records.updateRecord(record.id.get, Record.toJson(record))
        result should haveStatus(202)

        val getResult2 = get(result.header(HeaderNames.LOCATION).get)
        getResult2 should haveStatus(200)
        getResult2.json.as[BusinessDetailsRecord].mtdId shouldBe "ZZZZ56789012345".reverse
      }
    }

    "GET /agents-external-stubs/records/business-details/generate" should {
      "respond 200 with a minimal auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateBusinessDetails("foo", minimal = true)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("safeId") and haveProperty[String]("nino") and haveProperty[String](
            "mtdId"
          ) and haveProperty[Boolean]("propertyIncome") and notHaveProperty("businessData") and notHaveProperty(
            "propertyData"
          )
        )
      }

      "respond 200 with a complete auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateBusinessDetails("bar", minimal = false)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("safeId") and haveProperty[String]("nino") and haveProperty[String](
            "mtdId"
          ) and haveProperty[Boolean]("propertyIncome") and haveProperty[JsArray]("businessData") and haveProperty[
            JsObject
          ]("propertyData")
        )
      }
    }

    "GET /agents-external-stubs/records/vat-customer-information/generate" should {
      "respond 200 with a minimal auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateVatCustomerInformation("foo", minimal = true)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("vrn")
        )
      }

      "respond 200 with a complete auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateVatCustomerInformation("foo", minimal = false)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("vrn") and haveProperty[JsObject]("approvedInformation")
        )
      }
    }

    "GET /agents-external-stubs/records/legacy-agent/generate" should {
      "respond 200 with a minimal auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateLegacyAgent("foo", minimal = true)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("agentId") and haveProperty[String]("agentName") and haveProperty[String](
            "address1"
          ) and haveProperty[String]("address2") and haveProperty[Boolean]("isAgentAbroad")
        )
      }

      "respond 200 with a complete auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateLegacyAgent("foo", minimal = false)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("agentId") and haveProperty[String]("agentName") and haveProperty[String](
            "address1"
          ) and haveProperty[String]("address2") and haveProperty[Boolean]("isAgentAbroad") and haveProperty[String](
            "agentPhoneNo"
          ) and haveProperty[String]("postcode")
        )
      }
    }

    "GET /agents-external-stubs/records/legacy-relationship/generate" should {
      "respond 200 with a minimal auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateLegacyRelationship("foo", minimal = true)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("agentId")
        )
      }

      "respond 200 with a complete auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateLegacyRelationship("foo", minimal = false)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("agentId") and haveProperty[String]("nino") and haveProperty[String]("utr")
        )
      }
    }

    "GET /agents-external-stubs/records/business-partner-record/generate" should {
      "respond 200 with a minimal auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateBusinessPartnerRecord("foo", minimal = true)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("safeId") and haveProperty[Boolean]("businessPartnerExists") and haveProperty[Boolean](
            "isAnAgent"
          ) and haveProperty[Boolean]("isAnASAgent") and haveProperty[Boolean]("isAnIndividual") and haveProperty[
            Boolean
          ]("isAnOrganisation") and haveProperty[JsObject]("addressDetails")
        )
      }

      "respond 200 with a complete auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateBusinessPartnerRecord("foo", minimal = false)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("safeId") and haveProperty[Boolean]("businessPartnerExists") and haveProperty[Boolean](
            "isAnAgent"
          ) and haveProperty[Boolean]("isAnASAgent") and haveProperty[Boolean]("isAnIndividual") and haveProperty[
            Boolean
          ]("isAnOrganisation") and haveProperty[JsObject]("addressDetails") and haveProperty[String](
            "agentReferenceNumber"
          ) and haveProperty[String]("utr")
        )
      }
    }

    "GET /agents-external-stubs/records/ppt-registration/generate" should {
      "respond 200 with a minimal auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generatePPTSubscriptionDisplayRecord("foo", minimal = true)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("pptReference")
        )
      }

      "respond 200 with a complete auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generatePPTSubscriptionDisplayRecord("foo", minimal = false)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("pptReference")
        )
      }
    }

    "GET /agents-external-stubs/records/cbc-subscription/generate" should {
      "respond 200 with a minimal auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateCbcSubscriptionRecord("foo", minimal = true)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("cbcId")
        )
      }

      "respond 200 with a complete auto-generated entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = Records.generateCbcSubscriptionRecord("foo", minimal = false)
        result should haveStatus(200)
        result should haveValidJsonBody(
          haveProperty[String]("cbcId")
        )
      }
    }

    "GET /agents-external-stubs/records/stt-subscription/generate" should {
      "generate a deterministic valid record and link to the corresponding create route" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        Seq(true, false).foreach { minimal =>
          val result = Records.generateSttSubscriptionRecord("stt-seed", minimal)
          result should haveStatus(200)
          val record = result.json.as[SttAgentRecord]
          record shouldBe SttAgentRecord.generate("stt-seed")
          SttAgentRecord.validate(record).isValid shouldBe true
          result.json.as[Links].rel("create") shouldBe Some(
            routes.RecordsController.storeSttSubscriptionRecord(minimal).url
          )
        }
        Records.getRecords().json.as[JsObject].keys should not contain "SttAgentRecord"
      }

      "use the session ID as the default seed" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = get("/agents-external-stubs/records/stt-subscription/generate")
        result should haveStatus(200)
        result.json.as[SttAgentRecord] shouldBe SttAgentRecord.generate(session.sessionId)
        result.json.as[Links].rel("create") shouldBe Some(
          routes.RecordsController.storeSttSubscriptionRecord(false).url
        )
      }
    }

    "POST /agents-external-stubs/records/stt-subscription" should {
      "store a generated record and expose it through the records and HIP APIs" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val generated = Records.generateSttSubscriptionRecord("stt-create", minimal = false)
        val record = generated.json.as[SttAgentRecord]
        val createUrl = generated.json.as[Links].rel("create").value
        val created = post(createUrl, generated.json)
        created should haveStatus(201)

        val stored = get(created.json.as[Links].self.value)
        stored should haveStatus(200)
        stored.json.as[SttAgentRecord].copy(id = None) shouldBe record
        Records.getRecords().json.as[JsObject].keys should contain("SttAgentRecord")

        val hipContext = AuthContext.fromHeaders(
          "X-Session-ID"          -> session.sessionId,
          "correlationid"         -> "f0bd1f32-de51-45cc-9b18-0520d6e3ab1a",
          "X-Receipt-Date"        -> "2026-12-03T12:00:00Z",
          "X-Transmitting-System" -> "HIP",
          "X-Originating-System"  -> "MDTP-STC"
        )
        val subscription = get(s"/etmp/RESTAdapter/stc/subscription/${record.sttId}")(using hipContext)
        subscription should haveStatus(200)
        ((subscription.json \ "success").as[JsObject] - "processingDate" - "subsValidTo") shouldBe
          record.subscriptionJson
      }

      "store a supplied record with autoFill enabled and keep it isolated to the current planet" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val record = SttAgentRecord.generate("stt-supplied").copy(mobileNumber = Some("07988211282"))

        val created = post("/agents-external-stubs/records/stt-subscription", Json.toJson(record))
        created should haveStatus(201)
        val self = created.json.as[Links].self.value
        get(self).json.as[SttAgentRecord].copy(id = None) shouldBe record

        val otherSession = SignIn.signInAndGetSession()
        val otherContext = fromImplicitAuthenticatedSession(using otherSession)
        get(self)(using otherContext) should haveStatus(404)
      }

      "reject an invalid record without storing it" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val invalid = SttAgentRecord.generate("stt-invalid").copy(sttId = "invalid")

        val result = Records.createSttSubscriptionRecord(Json.toJson(invalid), autoFill = false)
        result.status should be >= 400
        Records.getRecords().json.as[JsObject].keys should not contain "SttAgentRecord"
      }

      "require a session for create and generate" in {
        given AuthContext = NotAuthorized
        val record = SttAgentRecord.generate("stt-unauthenticated")
        get("/agents-external-stubs/records/stt-subscription/generate") should haveStatus(401)
        post("/agents-external-stubs/records/stt-subscription", Json.toJson(record)) should haveStatus(401)
      }
    }
  }
}
