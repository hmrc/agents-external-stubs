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

import play.api.libs.json.{JsObject, JsValue, Json}
import play.api.libs.ws.WSClient
import play.api.test.Helpers.*
import uk.gov.hmrc.agentsexternalstubs.models.*
import uk.gov.hmrc.agentsexternalstubs.models.identifiers.Arn
import uk.gov.hmrc.agentsexternalstubs.repository.{KnownFactsRepository, RecordsRepository}
import uk.gov.hmrc.agentsexternalstubs.services.{RecordsService, UsersService}
import uk.gov.hmrc.agentsexternalstubs.support.*

import java.util.UUID

class HipSttStubControllerISpec extends ServerBaseISpec with TestRequests {

  lazy val wsClient: WSClient = app.injector.instanceOf[WSClient]
  private lazy val records = app.injector.instanceOf[RecordsRepository]
  private lazy val recordsService = app.injector.instanceOf[RecordsService]
  private lazy val knownFacts = app.injector.instanceOf[KnownFactsRepository]
  private lazy val users = app.injector.instanceOf[UsersService]

  private val arn = "TARN1234567"
  private val sttId = "XASTT0123456789"
  private val correlationId = "f0bd1f32-de51-45cc-9b18-0520d6e3ab1a"

  private def hipContext(session: AuthenticatedSession): AuthContext = AuthContext.fromHeaders(
    "X-Session-ID"          -> session.sessionId,
    "correlationid"         -> correlationId,
    "X-Receipt-Date"        -> "2026-12-03T12:00:00Z",
    "X-Transmitting-System" -> "HIP",
    "X-Originating-System"  -> "MDTP-STC"
  )

  "STT subscriptions" should {
    "persist POST data and enrolment known facts and retrieve it via GET and the generic records API" in {
      val session = SignIn.signInAndGetSession()
      given AuthContext = hipContext(session)
      val businessPartner = BusinessPartnerRecord.generate("stt-api").withAgentReferenceNumber(Some(arn))
      await(records.store(businessPartner, session.planetId))
      val payload = Json.obj(
        "contactName"     -> "John Mill",
        "addressLine1"    -> "350 But Close",
        "addressLine2"    -> "Greenwich",
        "addressLine3"    -> "London",
        "postcode"        -> "SE10 7KGT",
        "countryCode"     -> "GB",
        "telephoneNumber" -> "02081129921",
        "mobileNumber"    -> "07988211282",
        "email"           -> "jdoe@example.com"
      )

      val created = post[JsValue](s"/etmp/RESTAdapter/stc/subscription/${businessPartner.safeId}", payload)
      created.status shouldBe CREATED
      created.header("correlationid") shouldBe Some(correlationId)
      val id = (created.json \ "success" \ "stcId").as[String]
      id should fullyMatch regex "^XASTT[0-9]{10}$"
      val stored = await(recordsService.getRecord[SttAgentRecord, String](id, session.planetId)).value
      stored.subscriptionJson shouldBe payload
      val facts =
        await(knownFacts.findByEnrolmentKey(EnrolmentKey.from("HMRC-STT-AGENT", "STTID" -> id), session.planetId)).value
      facts.getVerifierValue("AgentReferenceNumber") shouldBe Some(arn)

      val retrieved = get(s"/etmp/RESTAdapter/stc/subscription/$id")
      retrieved.status shouldBe OK
      ((retrieved.json \ "success").as[JsObject] - "processingDate" - "subsValidTo") shouldBe payload
      val generic = get(s"/agents-external-stubs/records/${stored.id.value}")
      generic.status shouldBe OK
      (generic.json \ "sttId").as[String] shouldBe id
      val duplicate = post[JsValue](s"/etmp/RESTAdapter/stc/subscription/${businessPartner.safeId}", payload)
      duplicate.status shouldBe UNPROCESSABLE_ENTITY
      (duplicate.json \ "errors" \ "code").as[String] shouldBe "003"
      await(records.findByPlanetId(session.planetId)).count(_.isInstanceOf[SttAgentRecord]) shouldBe 1
    }

    "generate an STT record, group enrolment and matching ARN known fact when updating an agent" in {
      val planetId = UUID.randomUUID().toString
      val user = UserGenerator
        .agent("stt-sync")
        .withAssignedPrincipalEnrolment("HMRC-AS-AGENT", "AgentReferenceNumber", arn)
      await(users.createUser(user, planetId, Some(AG.Agent)))
      await(users.updateUser(user.userId, planetId, _.withAssignedPrincipalEnrolment("HMRC-STT-AGENT", "STTID", sttId)))

      val stored = await(recordsService.getRecord[SttAgentRecord, String](sttId, planetId)).value
      val businessPartner = await(recordsService.getRecord[BusinessPartnerRecord, Arn](Arn(arn), planetId)).value
      stored.safeId shouldBe businessPartner.safeId
      val facts =
        await(knownFacts.findByEnrolmentKey(EnrolmentKey.from("HMRC-STT-AGENT", "STTID" -> sttId), planetId)).value
      facts.getVerifierValue("AgentReferenceNumber") shouldBe Some(arn)
      val updatedUser = await(users.findByUserId(user.userId, planetId)).value
      updatedUser.assignedPrincipalEnrolments should contain(EnrolmentKey.from("HMRC-STT-AGENT", "STTID" -> sttId))
      updatedUser.recordIds should contain(stored.id.value)

      val custom = stored.copy(contactName = "Custom STT contact")
      await(records.store(custom, planetId))
      await(users.updateUser(user.userId, planetId, _.copy(name = Some("Updated agent"))))
      await(recordsService.getRecord[SttAgentRecord, String](sttId, planetId)).value shouldBe custom
      await(records.findByPlanetId(planetId)).count(_.isInstanceOf[SttAgentRecord]) shouldBe 1
    }

    "isolate subscriptions and known facts between planets" in {
      val record = SttAgentRecord.generate("isolated").copy(sttId = sttId)
      val ownerPlanet = UUID.randomUUID().toString
      await(records.store(record, ownerPlanet))
      await(knownFacts.upsert(record.knownFacts(arn, ownerPlanet), ownerPlanet))
      val session = SignIn.signInAndGetSession()
      given AuthContext = hipContext(session)
      val result = get(s"/etmp/RESTAdapter/stc/subscription/$sttId")
      result.status shouldBe UNPROCESSABLE_ENTITY
      (result.json \ "errors" \ "code").as[String] shouldBe "002"
      await(
        knownFacts.findByEnrolmentKey(EnrolmentKey.from("HMRC-STT-AGENT", "STTID" -> sttId), session.planetId)
      ) shouldBe None
    }
  }
}
