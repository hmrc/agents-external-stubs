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

import com.github.tomakehurst.wiremock.client.WireMock
import com.github.tomakehurst.wiremock.client.WireMock.{aResponse, stubFor, urlEqualTo}
import play.api.http.Status.*
import play.api.libs.json.{JsObject, JsValue}
import play.api.libs.ws.WSClient
import play.api.test.Helpers.{await, defaultAwaitTimeout}
import uk.gov.hmrc.agentsexternalstubs.models.*
import uk.gov.hmrc.agentsexternalstubs.models.AgentKnownFactCheckResponse.{AgentSuccessResponse, ValidationErrors}
import uk.gov.hmrc.agentsexternalstubs.models.BusinessPartnerRecord.AgencyDetails
import uk.gov.hmrc.agentsexternalstubs.models.VatCustomerInformationRecord.{ApprovedInformation, CustomerDetails, PPOB}
import uk.gov.hmrc.agentsexternalstubs.models.identifiers.{Arn, SuspensionDetails}
import uk.gov.hmrc.agentsexternalstubs.repository.RecordsRepository
import uk.gov.hmrc.agentsexternalstubs.services.{RecordsService, RelationshipRecordsService}
import uk.gov.hmrc.agentsexternalstubs.stubs.TestStubs
import uk.gov.hmrc.agentsexternalstubs.support.*

import java.time.{LocalDate, LocalDateTime}
import java.util.UUID

class HipStubControllerISpec extends ServerBaseISpec with TestRequests with TestStubs with WireMockSupport {

  lazy val wsClient: WSClient = app.injector.instanceOf[WSClient]
  lazy val repo: RecordsRepository = app.injector.instanceOf[RecordsRepository]
  lazy val recordsService: RecordsService = app.injector.instanceOf[RecordsService]
  lazy val relationshipRecordsService: RelationshipRecordsService =
    app.injector.instanceOf[RelationshipRecordsService]

  "HipStubController.displayAgentRelationship" when {

    "results are found" should {
      "return 200" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "ZARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        await(
          repo.store(
            RelationshipRecord(
              regime = "ITSA",
              arn = "ZARN1234567",
              idType = "none",
              refNumber = "012345678901234",
              active = true,
              startDate = Some(LocalDate.parse("2012-01-01"))
            ),
            session.planetId
          )
        )

        await(
          repo.store(
            RelationshipRecord(
              regime = "VATC",
              arn = "ZARN1234567",
              idType = "none",
              refNumber = "987654321",
              active = true,
              startDate = Some(LocalDate.parse("2017-12-31"))
            ),
            session.planetId
          )
        )

        val nameParts = UserGenerator.nameForIndividual("none/012345678901234").split(" ")
        val result = HipStub.displayAgentRelationship(
          regime = Some("ITSA"),
          isAnAgent = Some(true),
          activeOnly = Some(true),
          arn = Some("ZARN1234567")
        )

        result should haveStatus(OK)
        result.json.toString() should include(
          s"""relationshipDisplayResponse":[{"refNumber":"012345678901234","arn":"ZARN1234567","individual":{"firstName":"${nameParts.init
              .mkString(
                " "
              )}","lastName":"${nameParts.last}"},"dateFrom":"2012-01-01","dateTo":"9999-12-31","contractAccountCategory":"33"}]}"""
        )
      }
    }

    "no relationship records are found for an agent" should {
      "return a 422 error" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "ZARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        val result = HipStub.displayAgentRelationship(
          regime = Some("ITSA"),
          isAnAgent = Some(true),
          activeOnly = Some(true),
          arn = Some("ZARN1234567")
        )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"009","text":"No Relationships with activity"""
        )
      }
    }

    "no relationship records are found for a non-agent" should {
      "return a 422 error" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "ZARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        val result = HipStub.displayAgentRelationship(
          regime = Some("ITSA"),
          isAnAgent = Some(false),
          activeOnly = Some(true),
          refNumber = Some("123456789012345")
        )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"009","text":"No Relationships with activity"""
        )
      }
    }

    "no business partner record is found" should {
      "return a 422 error" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = HipStub.displayAgentRelationship()

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString() should include("""code":"009","text":"No Relationships with activity""")
      }
    }

    "there is an issue with the headers" should {
      "return a 422 error" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = HipStub.displayAgentRelationship(transmittingSystemHeader = None)

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"006","text":"Request could not be processed"""
        )
      }
    }

    "there is an issue with the query parameters" should {
      "return a 422 error" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = HipStub.displayAgentRelationship(regime = None)

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"001","text":"Missing SAP Number or Regime"""
        )
      }
    }

    "the agent is suspended" should {
      "return Agent Suspended error" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "ZARN1234567").toEnrolmentKey.get)
          )
        val storedUser: User = await(userService.createUser(user, session.planetId, Some(AG.Agent)))
        await(
          groupsService.updateGroup(storedUser.groupId.get, session.planetId, _.copy(suspendedRegimes = Set("ITSA")))
        )

        await(
          repo.store(
            RelationshipRecord(
              regime = "ITSA",
              arn = "ZARN1234567",
              idType = "none",
              refNumber = "012345678901234",
              active = true,
              startDate = Some(LocalDate.parse("2012-01-01"))
            ),
            session.planetId
          )
        )

        val result =
          HipStub.displayAgentRelationship(
            regime = Some("ITSA"),
            isAnAgent = Option(true),
            activeOnly = Option(true),
            arn = Some("ZARN1234567")
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include("""code":"059","text":"ZARN1234567 is currently suspended""")
      }
    }

    "there is no session" should {
      "return an unauthorized error" in {
        val result = wsClient.url(s"$url/etmp/RESTAdapter/rosm/agent-relationship").get().futureValue

        result should haveStatus(UNAUTHORIZED)
        result.json.toString should include("""{"code":"UNAUTHORIZED","reason":"SessionRecordNotFound"}""")
      }
    }

  }

  "HipStubController.updateAgentRelationship" when {
    "all request parameters are valid" should {
      "return Created" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "AARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        val result = HipStub.updateAgentRelationship()

        result should haveStatus(CREATED)
        result.json
          .toString() should include(
          """{"processingDate":"""
        )
      }

    }
    "the opposite VAT authorisation profile is active" should
      Seq("ALL00001" -> "VATCS001", "VATCS001" -> "ALL00001").foreach { case (activeProfile, requestedProfile) =>
        s"reject $requestedProfile with 004 until $activeProfile is removed for the same agent and VRN" in {
          given session: AuthenticatedSession = SignIn.signInAndGetSession()
          val arn = "AARN1234567"
          val otherArn = "AARN7654321"
          val vrn = "123456789"
          val otherVrn = "987654321"

          Seq(arn, otherArn).foreach { agentArn =>
            val user = UserGenerator
              .agent(agentArn)
              .copy(assignedPrincipalEnrolments =
                Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", agentArn).toEnrolmentKey.get)
              )
            await(userService.createUser(user, session.planetId, Some(AG.Agent)))
          }

          def update(profile: String, action: String = "0001", agentArn: String = arn, clientVrn: String = vrn) =
            HipStub.updateAgentRelationship(
              regime = "VATC",
              idType = Some("VRN"),
              refNumber = clientVrn,
              arn = agentArn,
              isExclusiveAgent = profile == "ALL00001",
              action = action,
              authProfile = Some(profile)
            )

          def relationships =
            await(
              relationshipRecordsService.findByKey(
                RelationshipRecord.fullKey("VATC", arn, "VRN", vrn),
                session.planetId
              )
            )

          update(activeProfile) should haveStatus(CREATED)
          val conflict = update(requestedProfile)
          conflict should haveStatus(UNPROCESSABLE_ENTITY)
          (conflict.json \ "errors" \ "code").as[String] shouldBe "004"
          (conflict.json \ "errors" \ "text").as[String] shouldBe "Incorrect Relationship Authorisation Profile"
          relationships.map(record => record.authProfile -> record.active) shouldBe Seq(Some(activeProfile) -> true)

          update(requestedProfile, clientVrn = otherVrn) should haveStatus(CREATED)
          update(activeProfile, action = "0002") should haveStatus(CREATED)
          relationships.exists(_.active) shouldBe false

          update(activeProfile, agentArn = otherArn) should haveStatus(CREATED)
          update(requestedProfile) should haveStatus(CREATED)
          relationships.filter(_.active).flatMap(_.authProfile) shouldBe Seq(requestedProfile)
        }
      }

    "an active opposite profile falls outside the VAT conflict lookup" should {
      val main = RelationshipRecord(
        regime = "VATC",
        arn = "AARN1234567",
        idType = "VRN",
        refNumber = "123456789",
        relationshipType = Some("ZA01"),
        authProfile = Some("ALL00001")
      )

      def allowSupportingWith(label: String, record: RelationshipRecord, inAnotherPlanet: Boolean = false): Unit =
        s"create the supporting relationship when the existing record differs in $label" in {
          given session: AuthenticatedSession = SignIn.signInAndGetSession()
          val user = UserGenerator
            .agent(main.arn)
            .copy(assignedPrincipalEnrolments =
              Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", main.arn).toEnrolmentKey.get)
            )
          await(userService.createUser(user, session.planetId, Some(AG.Agent)))

          val recordPlanet = if inAnotherPlanet then UUID.randomUUID().toString else session.planetId
          val id = await(repo.store(record, recordPlanet))

          HipStub.updateAgentRelationship(
            regime = main.regime,
            idType = Some(main.idType),
            refNumber = main.refNumber,
            arn = main.arn,
            isExclusiveAgent = false,
            relationshipType = main.relationshipType,
            authProfile = Some("VATCS001")
          ) should haveStatus(CREATED)

          await(repo.findById[RelationshipRecord](id, recordPlanet)) shouldBe Some(record.copy(id = Some(id)))
        }

      allowSupportingWith("planet", main, inAnotherPlanet = true)
      allowSupportingWith("regime", main.copy(regime = "ITSA"))
      allowSupportingWith("identifier type", main.copy(idType = "MTDBSA"))
      allowSupportingWith("relationship type", main.copy(relationshipType = Some("ZA02")))
    }

    "deauthorise with matching authProfile" should {
      "return Created and end the relationship" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "AARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        val createResult = HipStub.updateAgentRelationship()
        createResult should haveStatus(CREATED)

        val before = await(
          relationshipRecordsService.findByKey(
            RelationshipRecord.fullKey("ITSA", "AARN1234567", "MTDBSA", "1234"),
            session.planetId
          )
        )
        before.size shouldBe 1
        before.head.active shouldBe true

        val deAuthResult = HipStub.updateAgentRelationship(action = "0002", authProfile = Some("ALL00001"))

        deAuthResult should haveStatus(CREATED)
        deAuthResult.json.toString() should include("""{"processingDate":""")

        val after = await(
          relationshipRecordsService.findByKey(
            RelationshipRecord.fullKey("ITSA", "AARN1234567", "MTDBSA", "1234"),
            session.planetId
          )
        )
        after.size shouldBe 1
        after.head.active shouldBe false
        after.head.endDate shouldBe defined
      }
    }
    "deauthorise with mismatched authProfile" should {
      "return 014 and leave the relationship active" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "AARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        val createResult = HipStub.updateAgentRelationship()
        createResult should haveStatus(CREATED)

        val before = await(
          relationshipRecordsService.findByKey(
            RelationshipRecord.fullKey("ITSA", "AARN1234567", "MTDBSA", "1234"),
            session.planetId
          )
        )
        before.size shouldBe 1
        before.head.active shouldBe true

        // Attempt to deauthorise using a different authProfile to the one used when creating
        val deAuthResult =
          HipStub.updateAgentRelationship(action = "0002", authProfile = Some("ITSAS001"))

        deAuthResult should haveStatus(UNPROCESSABLE_ENTITY)
        deAuthResult.json.toString() should include("""code":"014","text":"No active relationship found"""")

        val after = await(
          relationshipRecordsService.findByKey(
            RelationshipRecord.fullKey("ITSA", "AARN1234567", "MTDBSA", "1234"),
            session.planetId
          )
        )
        after.size shouldBe 1
        after.head.active shouldBe true
        after.head.endDate should not be defined
      }
    }
    "there is an issue with the headers" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = HipStub.updateAgentRelationship(transmittingSystemHeader = None)

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"006","text":"Request could not be processed"""
        )
      }
    }

    "body contains invalid data" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = HipStub.updateAgentRelationship(idType = Some("CTUTR"))

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"013","text":"ID Type is invalid or missing"""
        )
      }
    }

    "no business partner record found" should {
      "return 404 Not Found" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = HipStub.updateAgentRelationship()

        result should haveStatus(NOT_FOUND)
        result.body should include(
          """no business partner record found"""
        )
      }
    }

    "agent is suspended" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "AARN1234567").toEnrolmentKey.get)
          )
        val storedUser: User = await(userService.createUser(user, session.planetId, Some(AG.Agent)))
        await(
          groupsService.updateGroup(storedUser.groupId.get, session.planetId, _.copy(suspendedRegimes = Set("ITSA")))
        )

        val result = HipStub.updateAgentRelationship()

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include("""code":"059","text":"AARN1234567 is currently suspended""")
      }
    }

    "vat customer is insolvent" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "AARN1234567").toEnrolmentKey.get)
          )
        val storedUser: User = await(userService.createUser(user, session.planetId, Some(AG.Agent)))
        await(
          groupsService.updateGroup(storedUser.groupId.get, session.planetId, _.copy(suspendedRegimes = Set("ITSA")))
        )

        await(
          repo.store(
            VatCustomerInformationRecord(
              vrn = "1234567890",
              approvedInformation = Some(
                ApprovedInformation(
                  customerDetails = CustomerDetails(isInsolvent = Some(true), mandationStatus = "???"),
                  PPOB = PPOB.gen.sample.get
                )
              )
            ),
            session.planetId
          )
        )

        val result = HipStub.updateAgentRelationship(regime = "VATC", idType = Some("VRN"), refNumber = "1234567890")

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include("""code":"094","text":"Insolvent Trader - request could not be completed""")
      }
    }

    "deauthorise and no relationship exists" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "AARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        val result = HipStub.updateAgentRelationship(action = "0002")

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include("""code":"014","text":"No active relationship found""")
      }
    }
  }

  "HipStubController.itsaTaxPayerBusinessDetails" when {
    "results are found" should {
      "return 200" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "ZARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        await(
          repo.store(
            BusinessDetailsRecord(
              safeId = "safe-1",
              nino = "AB732851A",
              mtdId = "WOHV90190595538"
            ),
            session.planetId
          )
        )

        val result = HipStub.itsaTaxPayerBusinessDetails()

        result should haveStatus(OK)
        result.json
          .toString() should include(
          """"nino":"AB732851A","mtdId":"WOHV90190595538",""".stripMargin
        )
      }
    }

    "results are found for a suffixless nino request" should {
      "return 200" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "ZARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        await(
          repo.store(
            BusinessDetailsRecord(
              safeId = "safe-1",
              nino = "AB732851A",
              mtdId = "WOHV90190595538"
            ),
            session.planetId
          )
        )

        val result = HipStub.itsaTaxPayerBusinessDetails(nino = Some("AB732851"))

        result should haveStatus(OK)
        result.json
          .toString() should include(
          """"nino":"AB732851A","mtdId":"WOHV90190595538",""".stripMargin
        )
      }
    }

    "results are found for a suffixless nino in database" should {
      "return 200" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "ZARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        await(
          repo.store(
            BusinessDetailsRecord(
              safeId = "safe-1",
              nino = "AB732851",
              mtdId = "WOHV90190595538"
            ),
            session.planetId
          )
        )

        val result = HipStub.itsaTaxPayerBusinessDetails(nino = Some("AB732851A"))

        result should haveStatus(OK)
        result.json
          .toString() should include(
          """"nino":"AB732851","mtdId":"WOHV90190595538",""".stripMargin
        )
      }
    }

    "results are not found due to suffix mismatch" should {
      "return 422" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "ZARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        await(
          repo.store(
            BusinessDetailsRecord(
              safeId = "safe-1",
              nino = "AB732851A",
              mtdId = "WOHV90190595538"
            ),
            session.planetId
          )
        )

        val result = HipStub.itsaTaxPayerBusinessDetails(nino = Some("AB732851B"))

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"006","text":"Subscription data not found"""
        )
      }
    }

    "no ITSA taxpayer record is found" should {
      "return a 422 error" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val user = UserGenerator
          .agent("foo")
          .copy(assignedPrincipalEnrolments =
            Seq(Enrolment("HMRC-AS-AGENT", "AgentReferenceNumber", "ZARN1234567").toEnrolmentKey.get)
          )
        await(userService.createUser(user, session.planetId, Some(AG.Agent)))

        val result = HipStub.itsaTaxPayerBusinessDetails()

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"006","text":"Subscription data not found"""
        )
      }
    }

    "there is an issue with the headers" should {
      "return a 422 error" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = HipStub.itsaTaxPayerBusinessDetails(transmittingSystemHeader = None)

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"006","text":"Request could not be processed"""
        )
      }
    }

    "there is an issue with the query parameters" should {
      "return a 422 error" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result = HipStub.itsaTaxPayerBusinessDetails(nino = None, mtdReference = None)

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json
          .toString() should include(
          """code":"006","text":"Request could not be processed"""
        )
      }
    }

    "there is no session" should {
      "return an unauthorized error" in {
        val result = wsClient.url(s"$url/etmp/RESTAdapter/itsa/taxpayer/business-details").get().futureValue

        result should haveStatus(UNAUTHORIZED)
        result.json.toString should include("""{"code":"UNAUTHORIZED","reason":"SessionRecordNotFound"}""")
      }
    }

  }

  "HipStubController.getAgentSubscription" when {
    "all request parameters are valid" should {
      "return the agent subscription response with status 200" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val (
          updateDetailsStatus,
          amlSupervisionUpdateStatus,
          directorPartnerUpdateStatus,
          acceptNewTermsStatus,
          reriskStatus
        ) = (
          UpdateDetailsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          AmlSupervisionUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          DirectorPartnerUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          AcceptNewTermsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          ReriskStatus(AgencyDetailsStatusValue.fromString("ACCEPTED"))
        )

        val safeId = "XA0000123456789"

        val arn = Generator.arn(safeId)

        val existingRecord = BusinessPartnerRecord(
          businessPartnerExists = true,
          safeId = "XA0000123456789",
          utr = Some("1234567890"),
          agentReferenceNumber = Some(arn.value),
          isAnAgent = true,
          isAnASAgent = true,
          isAnIndividual = true,
          individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
          organisation = None,
          addressDetails = BusinessPartnerRecord.UkAddress(
            addressLine1 = "10 New Street",
            addressLine2 = None,
            addressLine3 = None,
            addressLine4 = None,
            postalCode = "AA11AA",
            countryCode = "GB"
          ),
          contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
          agencyDetails = Some(
            BusinessPartnerRecord
              .AgencyDetails()
              .withAgencyName(Option("ABC Agency"))
              .withAgencyAddress(
                Some(
                  BusinessPartnerRecord.UkAddress(
                    "1 Agency Street",
                    None,
                    None,
                    None,
                    "NE1 1DE",
                    "GB"
                  )
                )
              )
              .withAgencyEmail(Some("abc@test.com"))
              .withAgencyTelephoneNumber(Some("01911234567"))
              .withSupervisoryBody(Some("HMRC"))
              .withMembershipNumber(Some("1234567890"))
              .withEvidenceObjectReference(Some("1234e4567-e89b-12d3-a456-426614174000"))
              .withUpdateDetailsStatus(Some(updateDetailsStatus))
              .withAmlSupervisionUpdateStatus(Some(amlSupervisionUpdateStatus))
              .withDirectorPartnerUpdateStatus(Some(directorPartnerUpdateStatus))
              .withAcceptNewTermsStatus(Some(acceptNewTermsStatus))
              .withReriskStatus(Some(reriskStatus))
          ),
          suspensionDetails = Some(SuspensionDetails(false, None)),
          id = None
        )

        await(repo.store(existingRecord, session.planetId))

        val result = HipStub.getSubscription(
          arn = arn.value
        )

        result should haveStatus(OK)

        result should haveValidJsonBody(haveProperty[JsObject]("success", not be empty))

        val json = result.json \ "success"

        (json \ "processingDate").as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "utr").as[String] should be("1234567890")
        (json \ "name").as[String] should be("ABC Agency")
        (json \ "addr1").as[String] should be("10 New Street")
        (json \ "addr2").toOption should be(empty)
        (json \ "addr3").toOption should be(empty)
        (json \ "addr4").toOption should be(empty)
        (json \ "postcode").as[String] should be("AA11AA")
        (json \ "country").as[String] should be("GB")
        (json \ "phone").as[String] should be("01911234567")
        (json \ "email").as[String] should be("abc@test.com")
        (json \ "suspensionStatus").as[String] should be("F")
        (json \ "regime").toOption should be(empty)
        (json \ "supervisoryBody").as[String] should be("HMRC")
        (json \ "membershipNumber").as[String] should be("1234567890")
        (json \ "evidenceObjectReference").as[String] should be("1234e4567-e89b-12d3-a456-426614174000")
        (json \ "updateDetailsStatus").as[String] should be("ACCEPTED")
        (json \ "updateDetailsLastUpdated").as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "updateDetailsLastSuccessfullyComplete")
          .as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "amlSupervisionUpdateStatus").as[String] should be("ACCEPTED")
        (json \ "amlSupervisionUpdateLastUpdated").as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "amlSupervisionUpdateLastSuccessfullyComplete")
          .as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "directorPartnerUpdateStatus").as[String] should be("ACCEPTED")
        (json \ "directorPartnerUpdateLastUpdated").as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "directorPartnerUpdateLastSuccessfullyComplete")
          .as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "acceptNewTermsStatus").as[String] should be("ACCEPTED")
        (json \ "acceptNewTermsLastUpdated").as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "acceptNewTermsLastSuccessfullyComplete")
          .as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "reriskStatus").as[String] should be("ACCEPTED")
        (json \ "reriskLastUpdated").as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
        (json \ "reriskLastSuccessfullyComplete").as[LocalDateTime] should be >= LocalDateTime.now().minusMinutes(1)
      }

      "return the agent subscription response with status 200 with list of regimes when agent is suspended" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val (
          updateDetailsStatus,
          amlSupervisionUpdateStatus,
          directorPartnerUpdateStatus,
          acceptNewTermsStatus,
          reriskStatus
        ) = (
          UpdateDetailsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          AmlSupervisionUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          DirectorPartnerUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          AcceptNewTermsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          ReriskStatus(AgencyDetailsStatusValue.fromString("ACCEPTED"))
        )

        val safeId = "XA0000123456789"

        val arn = Generator.arn(safeId)

        val existingRecord = BusinessPartnerRecord(
          businessPartnerExists = true,
          safeId = "XA0000123456789",
          utr = Some("1234567890"),
          agentReferenceNumber = Some(arn.value),
          isAnAgent = true,
          isAnASAgent = true,
          isAnIndividual = true,
          individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
          organisation = None,
          addressDetails = BusinessPartnerRecord.UkAddress(
            addressLine1 = "10 New Street",
            addressLine2 = None,
            addressLine3 = None,
            addressLine4 = None,
            postalCode = "AA11AA",
            countryCode = "GB"
          ),
          contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
          agencyDetails = Some(
            BusinessPartnerRecord
              .AgencyDetails()
              .withAgencyName(Option("ABC Agency"))
              .withAgencyAddress(
                Some(
                  BusinessPartnerRecord.UkAddress(
                    "1 Agency Street",
                    None,
                    None,
                    None,
                    "NE1 1DE",
                    "GB"
                  )
                )
              )
              .withAgencyEmail(Some("abc@test.com"))
              .withAgencyTelephoneNumber(Some("01911234567"))
              .withSupervisoryBody(Some("HMRC"))
              .withMembershipNumber(Some("1234567890"))
              .withEvidenceObjectReference(Some("1234e4567-e89b-12d3-a456-426614174000"))
              .withUpdateDetailsStatus(Some(updateDetailsStatus))
              .withAmlSupervisionUpdateStatus(Some(amlSupervisionUpdateStatus))
              .withDirectorPartnerUpdateStatus(Some(directorPartnerUpdateStatus))
              .withAcceptNewTermsStatus(Some(acceptNewTermsStatus))
              .withReriskStatus(Some(reriskStatus))
          ),
          suspensionDetails = Some(SuspensionDetails(suspensionStatus = true, regimes = Some(Set("VATC", "MTDIT")))),
          id = None
        )

        await(repo.store(existingRecord, session.planetId))

        val result = HipStub.getSubscription(
          arn = arn.value
        )

        result should haveStatus(OK)

        result should haveValidJsonBody(haveProperty[JsObject]("success", not be empty))

        val json = result.json \ "success"

        (json \ "suspensionStatus").as[String] should be("T")
        (json \ "regime").as[Seq[String]] should be(Seq("VATC", "MTDIT"))
      }
    }

    "base headers are invalid" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val (
          updateDetailsStatus,
          amlSupervisionUpdateStatus,
          directorPartnerUpdateStatus,
          acceptNewTermsStatus,
          reriskStatus
        ) = (
          UpdateDetailsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          AmlSupervisionUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          DirectorPartnerUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          AcceptNewTermsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          ReriskStatus(AgencyDetailsStatusValue.fromString("ACCEPTED"))
        )

        val existingRecord = BusinessPartnerRecord(
          businessPartnerExists = true,
          safeId = "XA0000123456789",
          agentReferenceNumber = Some("ZARN1234567"),
          isAnAgent = true,
          isAnASAgent = true,
          isAnIndividual = true,
          individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
          organisation = None,
          addressDetails = BusinessPartnerRecord.UkAddress(
            addressLine1 = "10 New Street",
            addressLine2 = None,
            addressLine3 = None,
            addressLine4 = None,
            postalCode = "AA11AA",
            countryCode = "GB"
          ),
          contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
          agencyDetails = Some(
            BusinessPartnerRecord
              .AgencyDetails()
              .withAgencyName(Option("ABC Agency"))
              .withAgencyAddress(
                Some(
                  BusinessPartnerRecord.UkAddress(
                    "1 Agency Street",
                    None,
                    None,
                    None,
                    "NE1 1DE",
                    "GB"
                  )
                )
              )
              .withAgencyEmail(Some("abc@test.com"))
              .withAgencyTelephoneNumber(Some("01911234567"))
              .withSupervisoryBody(Some("HMRC"))
              .withMembershipNumber(Some("1234567890"))
              .withEvidenceObjectReference(Some("1234e4567-e89b-12d3-a456-426614174000"))
              .withUpdateDetailsStatus(Some(updateDetailsStatus))
              .withAmlSupervisionUpdateStatus(Some(amlSupervisionUpdateStatus))
              .withDirectorPartnerUpdateStatus(Some(directorPartnerUpdateStatus))
              .withAcceptNewTermsStatus(Some(acceptNewTermsStatus))
              .withReriskStatus(Some(reriskStatus))
          ),
          suspensionDetails = Some(SuspensionDetails(false, None)),
          id = None
        )

        await(repo.store(existingRecord, session.planetId))

        val result =
          HipStub.getSubscription(
            arn = "ZARN1234567",
            transmittingSystemHeader = Some("NOT_HIP")
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"003","text":"Request could not be processed""")
      }
    }

    "arn is invalid" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result =
          HipStub.getSubscription(
            arn = "NO_ARN!"
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"003","text":"Request could not be processed""")
      }
    }

    "business partner record does not exist" should {
      "return 422 Subscription Data Not Found" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val safeId = "XA0000123456789"

        val arn = Generator.arn(safeId)

        val result =
          HipStub.getSubscription(
            arn = arn.value
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"006","text":"Subscription Data Not Found""")
      }
    }

    "if it's not an ASA agent" should {
      "return 422 unprocessable entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val (
          updateDetailsStatus,
          amlSupervisionUpdateStatus,
          directorPartnerUpdateStatus,
          acceptNewTermsStatus,
          reriskStatus
        ) = (
          UpdateDetailsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          AmlSupervisionUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          DirectorPartnerUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          AcceptNewTermsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")),
          ReriskStatus(AgencyDetailsStatusValue.fromString("ACCEPTED"))
        )

        val safeId = "XA0000123456789"

        val arn = Generator.arn(safeId)

        val existingRecord = BusinessPartnerRecord(
          businessPartnerExists = true,
          safeId = "XA0000123456789",
          utr = Some("1234567890"),
          agentReferenceNumber = Some(arn.value),
          isAnAgent = true,
          isAnASAgent = false,
          isAnIndividual = true,
          individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
          organisation = None,
          addressDetails = BusinessPartnerRecord.UkAddress(
            addressLine1 = "10 New Street",
            addressLine2 = None,
            addressLine3 = None,
            addressLine4 = None,
            postalCode = "AA11AA",
            countryCode = "GB"
          ),
          contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
          agencyDetails = Some(
            BusinessPartnerRecord
              .AgencyDetails()
              .withAgencyName(Option("ABC Agency"))
              .withAgencyAddress(
                Some(
                  BusinessPartnerRecord.UkAddress(
                    "1 Agency Street",
                    None,
                    None,
                    None,
                    "NE1 1DE",
                    "GB"
                  )
                )
              )
              .withAgencyEmail(Some("abc@test.com"))
              .withAgencyTelephoneNumber(Some("01911234567"))
              .withSupervisoryBody(Some("HMRC"))
              .withMembershipNumber(Some("1234567890"))
              .withEvidenceObjectReference(Some("1234e4567-e89b-12d3-a456-426614174000"))
              .withUpdateDetailsStatus(Some(updateDetailsStatus))
              .withAmlSupervisionUpdateStatus(Some(amlSupervisionUpdateStatus))
              .withDirectorPartnerUpdateStatus(Some(directorPartnerUpdateStatus))
              .withAcceptNewTermsStatus(Some(acceptNewTermsStatus))
              .withReriskStatus(Some(reriskStatus))
          ),
          suspensionDetails = Some(SuspensionDetails(false, None)),
          id = None
        )

        await(repo.store(existingRecord, session.planetId))

        val result =
          HipStub.getSubscription(
            arn = arn.value
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"006","text":"Subscription Data Not Found""")
      }
    }

    "there is no session" should {
      "return an unauthorized error" in {
        val arn = "ZARN1234567"

        val result =
          wsClient
            .url(s"$url/etmp/RESTAdapter/generic/agent/subscription/$arn")
            .get()
            .futureValue

        result should haveStatus(UNAUTHORIZED)
        result.json.toString should include("""{"code":"UNAUTHORIZED","reason":"SessionRecordNotFound"}""")
      }

      "return 200 for an agent-registration call without a session, resolving the planet from the ARN while a session is live on the default planet" in {
        SignIn.signInAndGetSession(planetId = Planet.DEFAULT)
        val arn = Generator.arn("XA0000123456789").value
        val planetId = agentRegistrationPlanetId
        await(repo.store(subscribedBusinessPartnerRecord(arn), planetId))

        given AuthContext = AgentRegistrationCall
        val result = HipStub.getSubscription(arn = arn)

        result should haveStatus(OK)
      }
    }
  }

  private object AgentRegistrationCall extends AuthContext {
    def headers: Seq[(String, String)] = Seq("User-Agent" -> "agent-registration-risking")
  }

  private object ApiCall extends AuthContext {
    def headers: Seq[(String, String)] = Seq("User-Agent" -> "api-test-client")
  }

  private val agentRegistrationPlanetId = "MMTAR_6af4596ecf2df910979dd432"

  private def subscribedBusinessPartnerRecord(arn: String): BusinessPartnerRecord = BusinessPartnerRecord(
    businessPartnerExists = true,
    safeId = "XA0000123456789",
    isAnIndividual = true,
    individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
    organisation = None,
    addressDetails = BusinessPartnerRecord.UkAddress(
      addressLine1 = "10 Old Street",
      addressLine2 = None,
      addressLine3 = None,
      addressLine4 = None,
      postalCode = "AA11AA",
      countryCode = "GB"
    ),
    contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
    agencyDetails = Some(
      AgencyDetails(
        agencyName = Some("Old Name"),
        agencyAddress = None,
        agencyEmail = None,
        agencyTelephone = None,
        supervisoryBody = None,
        membershipNumber = None,
        evidenceObjectReference = None,
        updateDetailsStatus = Some(UpdateDetailsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED"))),
        amlSupervisionUpdateStatus = Some(AmlSupervisionUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED"))),
        directorPartnerUpdateStatus =
          Some(DirectorPartnerUpdateStatus(AgencyDetailsStatusValue.fromString("ACCEPTED"))),
        acceptNewTermsStatus = Some(AcceptNewTermsStatus(AgencyDetailsStatusValue.fromString("ACCEPTED"))),
        reriskStatus = Some(ReriskStatus(AgencyDetailsStatusValue.fromString("ACCEPTED")))
      )
    ),
    suspensionDetails = Some(SuspensionDetails(false, None)),
    id = None
  ).copy(isAnAgent = true, isAnASAgent = true, agentReferenceNumber = Some(arn))

  private def unsubscribedBusinessPartnerRecord(safeId: String): BusinessPartnerRecord = BusinessPartnerRecord(
    businessPartnerExists = true,
    safeId = safeId,
    isAnIndividual = true,
    individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
    organisation = None,
    addressDetails = BusinessPartnerRecord.UkAddress(
      addressLine1 = "10 New Street",
      addressLine2 = None,
      addressLine3 = None,
      addressLine4 = None,
      postalCode = "AA11AA",
      countryCode = "GB"
    ),
    contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
    agencyDetails = None,
    suspensionDetails = None,
    id = None
  )

  private def createAgentSubscriptionWithValidPayload(safeId: String)(using AuthContext) =
    HipStub.createAgentSubscription(
      safeId = safeId,
      name = "Alex Rider",
      addr1 = "River House",
      addr2 = Some("London"),
      addr3 = None,
      addr4 = None,
      postcode = Some("W11AA"),
      country = "GB",
      phone = Some("01911234567"),
      email = "test@example.com",
      supervisoryBody = Some("Mi6"),
      membershipNumber = Some("MEM123"),
      evidenceObjectReference = Some("123e4567-e89b-12d3-a456-426614174000"),
      updateDetailsStatus = "ACCEPTED",
      amlSupervisionUpdateStatus = "PENDING",
      directorPartnerUpdateStatus = "REQUIRED",
      acceptNewTermsStatus = "ACCEPTED",
      reriskStatus = "REJECTED"
    )

  "HipStubController.createAgentSubscription" when {

    "all request parameters are valid" should {
      "return Created and update the business partner record" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val safeId = "XA0000123456789"
        val existingRecord = BusinessPartnerRecord(
          businessPartnerExists = true,
          safeId = safeId,
          isAnIndividual = true,
          individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
          organisation = None,
          addressDetails = BusinessPartnerRecord.UkAddress(
            addressLine1 = "10 New Street",
            addressLine2 = None,
            addressLine3 = None,
            addressLine4 = None,
            postalCode = "AA11AA",
            countryCode = "GB"
          ),
          contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
          agencyDetails = None,
          suspensionDetails = None,
          id = None
        )

        await(repo.store(existingRecord, session.planetId))

        val result = HipStub.createAgentSubscription(
          safeId = safeId,
          name = "Alex Rider",
          addr1 = "River House",
          addr2 = Some("London"),
          addr3 = None,
          addr4 = None,
          postcode = Some("W11AA"),
          country = "GB",
          phone = Some("01911234567"),
          email = "test@example.com",
          supervisoryBody = Some("Mi6"),
          membershipNumber = Some("MEM123"),
          evidenceObjectReference = Some("123e4567-e89b-12d3-a456-426614174000"),
          updateDetailsStatus = "ACCEPTED",
          amlSupervisionUpdateStatus = "PENDING",
          directorPartnerUpdateStatus = "REQUIRED",
          acceptNewTermsStatus = "ACCEPTED",
          reriskStatus = "REJECTED"
        )

        result should haveStatus(CREATED)
        result should haveValidJsonBody(
          haveProperty[JsObject]("success", not be empty)
        )

        val updated =
          await(recordsService.getRecordMaybeExt[BusinessPartnerRecord, SafeId](SafeId(safeId), session.planetId))
        updated shouldBe defined

        val record = updated.getOrElse(fail())
        record.isAnAgent shouldBe true
        record.isAnASAgent shouldBe true

        record.addressDetails match {
          case a: BusinessPartnerRecord.UkAddress =>
            a.addressLine1 shouldBe "River House"
            a.addressLine2 shouldBe Some("London")
            a.postalCode shouldBe "W11AA"
            a.countryCode shouldBe "GB"
          case other =>
            fail(s"Expected UkAddress but got: ${other.getClass.getSimpleName}")
        }

        val agentDetails = record.agencyDetails.getOrElse(fail())

        agentDetails.agencyAddress match {
          case Some(a: BusinessPartnerRecord.UkAddress) =>
            a.addressLine1 shouldBe "River House"
            a.addressLine2 shouldBe Some("London")
            a.postalCode shouldBe "W11AA"
            a.countryCode shouldBe "GB"
          case Some(other) =>
            fail(s"Expected UkAddress but got: ${other.getClass.getSimpleName}")
          case None =>
            fail("Expected agencyAddress to be defined")
        }

        agentDetails.agencyEmail shouldBe Some("test@example.com")
        agentDetails.agencyTelephone shouldBe Some("01911234567")
        agentDetails.supervisoryBody shouldBe Some("Mi6")
        agentDetails.membershipNumber shouldBe Some("MEM123")
        agentDetails.evidenceObjectReference shouldBe Some("123e4567-e89b-12d3-a456-426614174000")

        agentDetails.updateDetailsStatus match {
          case Some(UpdateDetailsStatus(status, lastUpdated, lastSuccessfulUpdate)) =>
            status shouldBe AgencyDetailsStatusValue.Accepted

            val now = LocalDateTime.now()
            lastUpdated should (be >= now.minusMinutes(1) and be <= now)
            lastSuccessfulUpdate should (be >= now.minusMinutes(1) and be <= now)

          case other =>
            fail(s"Expected UpdateDetailsStatus but got: $other")
        }
      }
    }

    "base headers are invalid" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val safeId = "XA0000123456789"
        val existingRecord = BusinessPartnerRecord(
          businessPartnerExists = true,
          safeId = safeId,
          isAnIndividual = true,
          individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
          organisation = None,
          addressDetails = BusinessPartnerRecord.UkAddress(
            addressLine1 = "10 New Street",
            addressLine2 = None,
            addressLine3 = None,
            addressLine4 = None,
            postalCode = "AA11AA",
            countryCode = "GB"
          ),
          contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
          agencyDetails = None,
          suspensionDetails = None,
          id = None
        )

        await(repo.store(existingRecord, session.planetId))

        val result =
          HipStub.createAgentSubscription(
            safeId = safeId,
            transmittingSystemHeader = Some("NOT_HIP")
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"003","text":"Request could not be processed""")
      }
    }

    "safeId is invalid" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result =
          HipStub.createAgentSubscription(
            safeId = "NOT_SAFE!"
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"003","text":"Request could not be processed""")
      }
    }

    "body contains invalid data" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val safeId = "XA0000123456789"
        val existingRecord = BusinessPartnerRecord(
          businessPartnerExists = true,
          safeId = safeId,
          isAnIndividual = true,
          individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
          organisation = None,
          addressDetails = BusinessPartnerRecord.UkAddress(
            addressLine1 = "10 New Street",
            addressLine2 = None,
            addressLine3 = None,
            addressLine4 = None,
            postalCode = "AA11AA",
            countryCode = "GB"
          ),
          contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
          agencyDetails = None,
          suspensionDetails = None,
          id = None
        )

        await(repo.store(existingRecord, session.planetId))

        val result =
          HipStub.createAgentSubscription(
            safeId = safeId,
            name = ""
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("Request could not be processed")
      }
    }

    "business partner record does not exist" should {
      "return 422 SAFE ID Not found" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val safeId = "XA0000123456789"

        val result =
          HipStub.createAgentSubscription(
            safeId = safeId
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"006","text":"SAFE ID Not found""")
      }
    }

    "business partner is already subscribed" should {
      "return 422 with already subscribed message" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val safeId = "XA0000123456789"
        val existingRecord = BusinessPartnerRecord(
          businessPartnerExists = true,
          safeId = safeId,
          isAnIndividual = true,
          individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
          organisation = None,
          addressDetails = BusinessPartnerRecord.UkAddress(
            addressLine1 = "10 New Street",
            addressLine2 = None,
            addressLine3 = None,
            addressLine4 = None,
            postalCode = "AA11AA",
            countryCode = "GB"
          ),
          contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
          agencyDetails = Some(
            AgencyDetails(
              agencyName = Some("existing"),
              agencyAddress = None,
              agencyEmail = None,
              agencyTelephone = None,
              supervisoryBody = None,
              membershipNumber = None,
              evidenceObjectReference = None,
              updateDetailsStatus = Some(
                UpdateDetailsStatus(
                  AgencyDetailsStatusValue.Accepted,
                  LocalDateTime.now(),
                  LocalDateTime.now()
                )
              ),
              amlSupervisionUpdateStatus = None,
              directorPartnerUpdateStatus = None,
              acceptNewTermsStatus = None,
              reriskStatus = None
            )
          ),
          suspensionDetails = None,
          id = None
        ).copy(
          isAnAgent = true,
          isAnASAgent = true,
          agentReferenceNumber = Some("ZARN1234567")
        )

        await(repo.store(existingRecord, session.planetId))

        val result =
          HipStub.createAgentSubscription(
            safeId = safeId,
            name = "Alex Rider",
            addr1 = "River House",
            addr2 = Some("London"),
            postcode = Some("W11AA"),
            country = "GB",
            phone = Some("01911234567"),
            email = "test@example.com"
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"061"""")
        result.json.toString should include("""BP has already a valid Agent Subscription ZARN1234567""")
      }
    }

    "there is no session" should {
      "return an unauthorized error" in {
        val safeId = "XA0000123456789"

        val result =
          wsClient
            .url(s"$url/etmp/RESTAdapter/generic/agent/subscription/$safeId")
            .post(play.api.libs.json.Json.obj("name" -> "x"))
            .futureValue

        result should haveStatus(UNAUTHORIZED)
        result.json.toString should include("""{"code":"UNAUTHORIZED","reason":"SessionRecordNotFound"}""")
      }

      "return 201 for an agent-registration call without a session, resolving the planet from the safeId while a session is live on the default planet" in {
        SignIn.signInAndGetSession(planetId = Planet.DEFAULT)
        val safeId = "XA0000123456789"
        val planetId = agentRegistrationPlanetId
        await(repo.store(unsubscribedBusinessPartnerRecord(safeId), planetId))

        given AuthContext = AgentRegistrationCall
        val result = createAgentSubscriptionWithValidPayload(safeId)

        result should haveStatus(CREATED)
        await(recordsService.getRecordMaybeExt[BusinessPartnerRecord, SafeId](SafeId(safeId), planetId))
          .map(_.isAnASAgent) shouldBe Some(true)
      }

      "return 201 for an API call without a session, resolving the planet from the safeId when no session is live on the default planet" in {
        val safeId = "XA0000123456789"
        await(repo.store(unsubscribedBusinessPartnerRecord(safeId), "some-other-planet"))

        given AuthContext = ApiCall
        val result = createAgentSubscriptionWithValidPayload(safeId)

        result should haveStatus(CREATED)
        await(recordsService.getRecordMaybeExt[BusinessPartnerRecord, SafeId](SafeId(safeId), "some-other-planet"))
          .map(_.isAnASAgent) shouldBe Some(true)
      }

      "return 422 for an API call without a session, staying on the default planet while a session is live there" in {
        SignIn.signInAndGetSession(planetId = Planet.DEFAULT)
        val safeId = "XA0000123456789"
        val planetId = agentRegistrationPlanetId
        await(repo.store(unsubscribedBusinessPartnerRecord(safeId), planetId))

        given AuthContext = ApiCall
        val result = createAgentSubscriptionWithValidPayload(safeId)

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"006","text":"SAFE ID Not found""")
        await(recordsService.getRecordMaybeExt[BusinessPartnerRecord, SafeId](SafeId(safeId), planetId))
          .map(_.isAnASAgent) shouldBe Some(false)
      }

      "return 422 for an agent-registration call without a session when the safeId exists on no planet" in {
        SignIn.signInAndGetSession(planetId = Planet.DEFAULT)
        val safeId = "XA0000123456789"

        given AuthContext = AgentRegistrationCall
        val result = createAgentSubscriptionWithValidPayload(safeId)

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"006","text":"SAFE ID Not found""")
      }
    }
  }

  "HipStubController.amendAgentSubscription" when {

    def businessPartnerRecord(arn: String) = BusinessPartnerRecord(
      businessPartnerExists = true,
      safeId = "XA0000123456789",
      isAnIndividual = true,
      individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
      organisation = None,
      addressDetails = BusinessPartnerRecord.UkAddress(
        addressLine1 = "10 Old Street",
        addressLine2 = None,
        addressLine3 = None,
        addressLine4 = None,
        postalCode = "AA11AA",
        countryCode = "GB"
      ),
      contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
      agencyDetails = Some(
        AgencyDetails(
          agencyName = Some("Old Name"),
          agencyAddress = None,
          agencyEmail = None,
          agencyTelephone = None,
          supervisoryBody = None,
          membershipNumber = None,
          evidenceObjectReference = None,
          updateDetailsStatus = None,
          amlSupervisionUpdateStatus = None,
          directorPartnerUpdateStatus = None,
          acceptNewTermsStatus = None,
          reriskStatus = None
        )
      ),
      suspensionDetails = None,
      id = None
    ).copy(
      isAnAgent = true,
      isAnASAgent = true,
      agentReferenceNumber = Some(arn)
    )
    "all request parameters are valid" should {
      "return OK and amend the business partner record" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val arn = "ZARN0001391"

        val existingRecord = businessPartnerRecord(arn)

        await(repo.store(existingRecord, session.planetId))

        val result =
          HipStub.amendAgentSubscription(
            arn = arn,
            name = Some("Alex Rider"),
            addr1 = Some("River House"),
            addr2 = Some("London"),
            addr3 = Some("Westminster"),
            addr4 = Some("UK"),
            postcode = Some("W11AA"),
            country = Some("GB"),
            phone = Some("01911234567"),
            email = Some("test@example.com"),
            supervisoryBody = Some("Mi6"),
            membershipNumber = Some("MEM123"),
            evidenceObjectReference = Some("123e4567-e89b-12d3-a456-426614174000"),
            updateDetailsStatus = Some("ACCEPTED"),
            amlSupervisionUpdateStatus = Some("PENDING"),
            directorPartnerUpdateStatus = Some("REQUIRED"),
            acceptNewTermsStatus = Some("ACCEPTED"),
            reriskStatus = Some("REJECTED")
          )

        result should haveStatus(OK)
        result should haveValidJsonBody(
          haveProperty[JsObject]("success", not be empty)
        )

        val updated =
          await(
            recordsService.getRecordMaybeExt[BusinessPartnerRecord, Arn](
              Arn(arn),
              session.planetId
            )
          )

        updated shouldBe defined
        val record = updated.getOrElse(fail())

        record.agentReferenceNumber shouldBe Some(arn)

        record.addressDetails match {
          case a: BusinessPartnerRecord.UkAddress =>
            a.addressLine1 shouldBe "River House"
            a.addressLine2 shouldBe Some("London")
            a.postalCode shouldBe "W11AA"
            a.countryCode shouldBe "GB"
          case other =>
            fail(s"Expected UkAddress but got: ${other.getClass.getSimpleName}")
        }

        val agentDetails = record.agencyDetails.getOrElse(fail())

        agentDetails.agencyName shouldBe Some("Alex Rider")
        agentDetails.agencyEmail shouldBe Some("test@example.com")
        agentDetails.agencyTelephone shouldBe Some("01911234567")
        agentDetails.supervisoryBody shouldBe Some("Mi6")
        agentDetails.membershipNumber shouldBe Some("MEM123")
        agentDetails.evidenceObjectReference shouldBe Some("123e4567-e89b-12d3-a456-426614174000")

        agentDetails.updateDetailsStatus match {
          case Some(UpdateDetailsStatus(status, lastUpdated, lastSuccessfulUpdate)) =>
            status shouldBe AgencyDetailsStatusValue.Accepted

            val now = LocalDateTime.now()
            lastUpdated should (be >= now.minusMinutes(1) and be <= now)
            lastSuccessfulUpdate should (be >= now.minusMinutes(1) and be <= now)

          case other =>
            fail(s"Expected UpdateDetailsStatus but got: $other")
        }
      }
    }

    "all request fields are empty" should {
      "return OK and leave the record mostly unchanged" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val arn = "ZARN0001392"

        val existingRecord = BusinessPartnerRecord(
          businessPartnerExists = true,
          safeId = "XA0000123456789",
          isAnIndividual = true,
          individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
          organisation = None,
          addressDetails = BusinessPartnerRecord.UkAddress(
            addressLine1 = "10 Old Street",
            addressLine2 = None,
            addressLine3 = None,
            addressLine4 = None,
            postalCode = "AA11AA",
            countryCode = "GB"
          ),
          contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
          agencyDetails = Some(
            AgencyDetails(
              agencyName = Some("Old Name"),
              agencyAddress = None,
              agencyEmail = None,
              agencyTelephone = None,
              supervisoryBody = None,
              membershipNumber = None,
              evidenceObjectReference = None,
              updateDetailsStatus = None,
              amlSupervisionUpdateStatus = None,
              directorPartnerUpdateStatus = None,
              acceptNewTermsStatus = None,
              reriskStatus = None
            )
          ),
          suspensionDetails = None,
          id = None
        ).copy(
          isAnAgent = true,
          isAnASAgent = true,
          agentReferenceNumber = Some(arn)
        )

        await(repo.store(existingRecord, session.planetId))

        val result = HipStub.amendAgentSubscription(
          arn = arn,
          name = None,
          addr1 = None,
          addr2 = None,
          addr3 = None,
          addr4 = None,
          postcode = None,
          country = None,
          phone = None,
          email = None,
          supervisoryBody = None,
          membershipNumber = None,
          evidenceObjectReference = None,
          updateDetailsStatus = None,
          amlSupervisionUpdateStatus = None,
          directorPartnerUpdateStatus = None,
          acceptNewTermsStatus = None,
          reriskStatus = None
        )

        result should haveStatus(OK)
        val updated = await(recordsService.getRecordMaybeExt[BusinessPartnerRecord, Arn](Arn(arn), session.planetId))
        updated shouldBe defined

        val record = updated.getOrElse(fail())
        val agentDetails = record.agencyDetails.getOrElse(fail())

        agentDetails.agencyName shouldBe Some("Old Name")
        agentDetails.agencyEmail shouldBe None
        agentDetails.agencyTelephone shouldBe None
        agentDetails.updateDetailsStatus shouldBe None
      }
    }

    "partial payload" should {
      "update only the provided fields and leave others unchanged" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val arn = "ZARN0001393"

        val existingRecord = businessPartnerRecord(arn)
        await(repo.store(existingRecord, session.planetId))

        val result = HipStub.amendAgentSubscription(
          arn = arn,
          name = Some("James Bond"),
          email = Some("jbond@mi6.co.uk")
        )

        result should haveStatus(OK)

        val updated = await(recordsService.getRecordMaybeExt[BusinessPartnerRecord, Arn](Arn(arn), session.planetId))
        val agentDetails = updated.get.agencyDetails.getOrElse(fail())

        agentDetails.agencyName shouldBe Some("James Bond")
        agentDetails.agencyEmail shouldBe Some("jbond@mi6.co.uk")
        agentDetails.agencyTelephone shouldBe None // unchanged
        agentDetails.supervisoryBody shouldBe None
      }
    }

    "address only payload" should {
      "update only the address fields" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val arn = "ZARN0001394"

        val existingRecord = businessPartnerRecord(arn)
        await(repo.store(existingRecord, session.planetId))

        val result = HipStub.amendAgentSubscription(
          arn = arn,
          addr1 = Some("MI6 HQ"),
          addr2 = Some("Vauxhall"),
          postcode = Some("SW1A1AA"),
          country = Some("GB")
        )

        result should haveStatus(OK)

        val updated = await(recordsService.getRecordMaybeExt[BusinessPartnerRecord, Arn](Arn(arn), session.planetId))
        updated.get.addressDetails match {
          case a: BusinessPartnerRecord.UkAddress =>
            a.addressLine1 shouldBe "MI6 HQ"
            a.addressLine2 shouldBe Some("Vauxhall")
            a.postalCode shouldBe "SW1A1AA"
          case other => fail(s"Expected UkAddress but got ${other.getClass.getSimpleName}")
        }
      }
    }

    "status only payload" should {
      "update only the status fields" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val arn = "ZARN0001395"

        val existingRecord = businessPartnerRecord(arn)
        await(repo.store(existingRecord, session.planetId))

        val result = HipStub.amendAgentSubscription(
          arn = arn,
          updateDetailsStatus = Some("ACCEPTED"),
          amlSupervisionUpdateStatus = Some("REJECTED")
        )

        result should haveStatus(OK)

        val updated = await(recordsService.getRecordMaybeExt[BusinessPartnerRecord, Arn](Arn(arn), session.planetId))
        val agentDetails = updated.get.agencyDetails.getOrElse(fail())

        agentDetails.updateDetailsStatus.map(_.status) shouldBe Some(AgencyDetailsStatusValue.Accepted)
        agentDetails.amlSupervisionUpdateStatus.map(_.status) shouldBe Some(AgencyDetailsStatusValue.Rejected)
        agentDetails.directorPartnerUpdateStatus shouldBe None
      }
    }

    "payload with invalid enum values" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()
        val arn = "ZARN0001396"

        val existingRecord = businessPartnerRecord(arn)
        await(repo.store(existingRecord, session.planetId))

        val result = HipStub.amendAgentSubscription(
          arn = arn,
          updateDetailsStatus = Some("NOT_A_STATUS")
        )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("Request could not be processed")
      }
    }

    "base headers are invalid" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result =
          HipStub.amendAgentSubscription(
            arn = "ZARN0001391",
            transmittingSystemHeader = Some("NOT_HIP")
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"003","text":"Request could not be processed""")
      }
    }

    "arn is invalid" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result =
          HipStub.amendAgentSubscription(
            arn = "NOT_AN_ARN"
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"003","text":"Request could not be processed""")
      }
    }

    "body contains invalid data" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result =
          HipStub.amendAgentSubscription(
            arn = "ZARN0001391",
            name = Some("")
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("Request could not be processed")
      }
    }

    "subscription does not exist" should {
      "return 422 Subscription Data Not Found" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result =
          HipStub.amendAgentSubscription(
            arn = "ZARN0001391",
            name = Some("Alex Rider")
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"006","text":"Subscription Data Not Found""")
      }
    }

    "there is no session" should {
      "return an unauthorized error" in {
        val arn = "ZARN0001391"

        val result =
          wsClient
            .url(s"$url/etmp/RESTAdapter/generic/agent/subscription/$arn")
            .put(play.api.libs.json.Json.obj("name" -> "x"))
            .futureValue

        result should haveStatus(UNAUTHORIZED)
        result.json.toString should include("""{"code":"UNAUTHORIZED","reason":"SessionRecordNotFound"}""")
      }

      "return 200 for an agent-registration call without a session, resolving the planet from the ARN while a session is live on the default planet" in {
        SignIn.signInAndGetSession(planetId = Planet.DEFAULT)
        val arn = "ZARN0001391"
        val planetId = agentRegistrationPlanetId
        await(repo.store(businessPartnerRecord(arn), planetId))

        given AuthContext = AgentRegistrationCall
        val result = HipStub.amendAgentSubscription(arn = arn, name = Some("Alex Rider"))

        result should haveStatus(OK)
        await(recordsService.getRecordMaybeExt[BusinessPartnerRecord, Arn](Arn(arn), planetId))
          .flatMap(_.agencyDetails.flatMap(_.agencyName)) shouldBe Some("Alex Rider")
      }
    }
  }

  private def ucrIdentifierValue(json: JsValue, identifierType: String): Option[String] =
    ((json \ "results")(0) \ "identifiers")
      .as[Seq[JsValue]]
      .find(i => (i \ "identifier" \ "type").as[String] == identifierType)
      .map(i => (i \ "identifier" \ "value").as[String])

  private def ucrIdentifierTypes(json: JsValue): Seq[String] =
    ((json \ "results")(0) \ "identifiers")
      .as[Seq[JsValue]]
      .map(i => (i \ "identifier" \ "type").as[String])

  "HipStubController.ucrIndividualIdentifierSearch" should {

    "return 200 with identifiers extracted from user enrolments when searching by NINO" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()
      val nino = "AB123456C"
      val user = UserGenerator
        .individual(nino = nino)
        .copy(
          utr = Some("1234567890"),
          assignedPrincipalEnrolments = Seq(
            Enrolment("HMRC-MTD-VAT", "VRN", "462783770").toEnrolmentKey.get
          )
        )
      await(userService.createUser(user, session.planetId, Some(AG.Individual)))

      val result = HipStub.ucrIndividualIdentifierSearch(identifierType = "NINO", identifierValue = nino)

      result should haveStatus(OK)
      val json = result.json
      (json \ "status" \ "code").as[String] shouldBe "001"
      ucrIdentifierValue(json, "NINO") shouldBe Some("AB123456C")
      ucrIdentifierValue(json, "UTR") shouldBe Some("1234567890")
      ucrIdentifierValue(json, "VRN") shouldBe Some("462783770")
    }

    "return 200 with only NINO and UTR when user has no VAT or PAYE enrolments" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()
      val nino = "AB654321D"
      val user = UserGenerator.individual(nino = nino).copy(utr = Some("9876543210"))
      await(userService.createUser(user, session.planetId, Some(AG.Individual)))

      val result = HipStub.ucrIndividualIdentifierSearch(identifierType = "NINO", identifierValue = nino)

      result should haveStatus(OK)
      val json = result.json
      (json \ "status" \ "code").as[String] shouldBe "001"
      ucrIdentifierValue(json, "NINO") shouldBe Some("AB654321D")
      ucrIdentifierValue(json, "UTR") shouldBe Some("9876543210")
      ucrIdentifierTypes(json) should contain noneOf ("VRN", "EMPREF")
    }

    "return 200 with no-match response when user is not found" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()

      val result = HipStub.ucrIndividualIdentifierSearch(identifierType = "NINO", identifierValue = "AB999999D")

      result should haveStatus(OK)
      val json = result.json
      (json \ "status" \ "code").as[String] shouldBe "004"
      (json \ "status" \ "description").as[String] shouldBe "No match found"
      (json \ "results").as[Seq[JsValue]] shouldBe empty
    }

    "return 422 when HIP base headers are missing" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()

      val result = HipStub.ucrIndividualIdentifierSearch(
        identifierType = "NINO",
        identifierValue = "AB000000A",
        transmittingSystemHeader = None
      )

      result should haveStatus(UNPROCESSABLE_ENTITY)
    }

    "return 400 when system-id header is missing" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()

      val result = HipStub.ucrIndividualIdentifierSearch(
        identifierType = "NINO",
        identifierValue = "AB000000A",
        systemId = None
      )

      result should haveStatus(BAD_REQUEST)
    }
  }

  "HipStubController.ucrOrganisationIdentifierSearch" should {

    "return 200 with UTR, VRN and EMPREF identifiers when searching by CT UTR" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()
      val ctUtr = "1234567890"
      val user = UserGenerator
        .organisation()
        .copy(assignedPrincipalEnrolments =
          Seq(
            Enrolment("IR-CT", "UTR", ctUtr).toEnrolmentKey.get,
            Enrolment("HMRC-MTD-VAT", "VRN", "462783770").toEnrolmentKey.get,
            EnrolmentKey.from("IR-PAYE", "TaxOfficeNumber" -> "123", "TaxOfficeReference" -> "A45678")
          )
        )
      await(userService.createUser(user, session.planetId, Some(AG.Organisation)))

      val result = HipStub.ucrOrganisationIdentifierSearch(identifierValue = ctUtr)

      result should haveStatus(OK)
      val json = result.json
      (json \ "status" \ "code").as[String] shouldBe "001"
      ucrIdentifierValue(json, "UTR") shouldBe Some("1234567890")
      ucrIdentifierValue(json, "VRN") shouldBe Some("462783770")
      ucrIdentifierValue(json, "EMPREF") shouldBe Some("123/A45678")
    }

    "return 200 with only UTR when organisation has no VAT or PAYE enrolments" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()
      val ctUtr = "5554443332"
      val user = UserGenerator
        .organisation()
        .copy(assignedPrincipalEnrolments = Seq(Enrolment("IR-CT", "UTR", ctUtr).toEnrolmentKey.get))
      await(userService.createUser(user, session.planetId, Some(AG.Organisation)))

      val result = HipStub.ucrOrganisationIdentifierSearch(identifierValue = ctUtr)

      result should haveStatus(OK)
      val json = result.json
      (json \ "status" \ "code").as[String] shouldBe "001"
      ucrIdentifierValue(json, "UTR") shouldBe Some("5554443332")
      ucrIdentifierTypes(json) should contain noneOf ("VRN", "EMPREF")
    }

    "return 200 with no-match response when organisation is not found" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()

      val result = HipStub.ucrOrganisationIdentifierSearch(identifierValue = "0000000001")

      result should haveStatus(OK)
      val json = result.json
      (json \ "status" \ "code").as[String] shouldBe "004"
      (json \ "status" \ "description").as[String] shouldBe "No match found"
      (json \ "results").as[Seq[JsValue]] shouldBe empty
    }

    "return 422 when HIP base headers are missing" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()

      val result = HipStub.ucrOrganisationIdentifierSearch(
        identifierValue = "1234567890",
        transmittingSystemHeader = None
      )

      result should haveStatus(UNPROCESSABLE_ENTITY)
    }

    "return 400 when system-id header is missing" in {
      given session: AuthenticatedSession = SignIn.signInAndGetSession()

      val result = HipStub.ucrOrganisationIdentifierSearch(
        identifierValue = "1234567890",
        systemId = None
      )

      result should haveStatus(BAD_REQUEST)
    }
  }

  "HipStubController.getTrustKnownFactsUTR" should {
    "return 200 for a happy path" in {
      val session = SignIn.signInAndGetSession()
      given AuthContext = AuthContext.fromTokenAndSessionId(session.authToken, session.sessionId)

      userService
        .updateUser(
          session.userId,
          session.planetId,
          _.copy(
            credentialRole = Some(User.CR.Admin),
            name = Some("Trust User"),
            address = Some(User.Address(line1 = Some("1 Street"), countryCode = Some("GB")))
          )
        )
        .futureValue

      val currentUser =
        userService.findByUserId(session.userId, session.planetId).futureValue.getOrElse(fail("Missing user"))
      val groupId = currentUser.groupId.getOrElse(fail("Missing group id"))

      groupsService
        .updateGroup(
          groupId,
          session.planetId,
          group =>
            group.copy(
              affinityGroup = "Organisation",
              principalEnrolments = group.principalEnrolments :+ Enrolment("HMRC-TERS-ORG", "SAUTR", "1234567890")
            )
        )
        .futureValue

      val response = HipStub.getTrustKnownFactsUtr("1234567890")
      response should haveStatus(200)
      noException shouldBe thrownBy(response.json.as[AgentSuccessResponse])
    }

    "import an API Platform test user and retry when the local user is missing" in {
      val utr = "8876543210"
      stubFor(
        WireMock
          .get(urlEqualTo(s"/organisations/trustUtr/$utr"))
          .willReturn(
            aResponse()
              .withStatus(200)
              .withBody(s"""{
                |  "userId": "trust-utr-api-test-user",
                |  "userFullName": "Trust UTR Organisation",
                |  "organisationDetails": {
                |    "name": "Trust UTR Organisation",
                |    "address": {
                |      "line1": "1 Test Street",
                |      "line2": "London",
                |      "postcode": "AA1 1AA"
                |    }
                |  },
                |  "trustsUniqueTaxpayerReference": "$utr"
                |}""".stripMargin)
          )
      )
      val session = SignIn.signInAndGetSession(planetId = Planet.DEFAULT)
      given AuthContext = AuthContext.fromTokenAndSessionId(session.authToken, session.sessionId)

      val response = HipStub.getTrustKnownFactsUtr(utr)

      response should haveStatus(OK)
      response.json.as[AgentSuccessResponse].success.trustDetails.utr shouldBe Some(utr)
    }

    "return 401 when no session exists" in {
      given AuthContext = NotAuthorized
      HipStub.getTrustKnownFactsUtr("1234567890") should haveStatus(UNAUTHORIZED)
    }

    "return 422 for invalid utr length" in {
      val session = SignIn.signInAndGetSession()
      given AuthContext = AuthContext.fromTokenAndSessionId(session.authToken, session.sessionId)

      val response = HipStub.getTrustKnownFactsUtr("12345678901234567890") // 20 digits, invalid
      response should haveStatus(UNPROCESSABLE_ENTITY)
      noException shouldBe thrownBy(response.json.as[ValidationErrors])
    }
  }

  "HipStubController.getTrustKnownFactsURN" should {
    "return 200 for a happy path" in {
      val session = SignIn.signInAndGetSession()
      given AuthContext = AuthContext.fromTokenAndSessionId(session.authToken, session.sessionId)

      userService
        .updateUser(
          session.userId,
          session.planetId,
          _.copy(
            credentialRole = Some(User.CR.Admin),
            name = Some("Trust User"),
            address = Some(User.Address(line1 = Some("1 Street"), countryCode = Some("GB")))
          )
        )
        .futureValue

      val currentUser =
        userService.findByUserId(session.userId, session.planetId).futureValue.getOrElse(fail("Missing user"))
      val groupId = currentUser.groupId.getOrElse(fail("Missing group id"))

      groupsService
        .updateGroup(
          groupId,
          session.planetId,
          group =>
            group.copy(
              affinityGroup = "Organisation",
              principalEnrolments = group.principalEnrolments :+ Enrolment("HMRC-TERSNT-ORG", "URN", "AATRUST00000000")
            )
        )
        .futureValue

      val response = HipStub.getTrustKnownFactsUrn("AATRUST00000000")
      response should haveStatus(200)
      noException shouldBe thrownBy(response.json.as[AgentSuccessResponse])
    }

    "import an API Platform test user and retry when the local user is missing" in {
      val urn = "XATRUST12345678"
      stubFor(
        WireMock
          .get(urlEqualTo(s"/organisations/trustUrn/$urn"))
          .willReturn(
            aResponse()
              .withStatus(200)
              .withBody(s"""{
                |  "userId": "trust-urn-api-test-user",
                |  "userFullName": "Trust URN Organisation",
                |  "organisationDetails": {
                |    "name": "Trust URN Organisation",
                |    "address": {
                |      "line1": "2 Test Street",
                |      "line2": "London",
                |      "postcode": "AA1 1AB"
                |    }
                |  },
                |  "trustsUniqueReferenceNumber": "$urn"
                |}""".stripMargin)
          )
      )
      val session = SignIn.signInAndGetSession(planetId = Planet.DEFAULT)
      given AuthContext = AuthContext.fromTokenAndSessionId(session.authToken, session.sessionId)

      val response = HipStub.getTrustKnownFactsUrn(urn)

      response should haveStatus(OK)
      response.json.as[AgentSuccessResponse].success.trustDetails.urn shouldBe Some(urn)
    }

    "return 401 when no session exists" in {
      given AuthContext = NotAuthorized
      HipStub.getTrustKnownFactsUrn("aatrust00000000") should haveStatus(UNAUTHORIZED)
    }

    "return 422 for invalid urn" in {
      val session = SignIn.signInAndGetSession()
      given AuthContext = AuthContext.fromTokenAndSessionId(session.authToken, session.sessionId)

      val response = HipStub.getTrustKnownFactsUrn("BAD")
      response should haveStatus(UNPROCESSABLE_ENTITY)
      noException shouldBe thrownBy(response.json.as[ValidationErrors])
    }
  }

  "HipStubController.etmpRegistrationServices" when {

    def businessPartnerRecord(utr: String) = BusinessPartnerRecord(
      businessPartnerExists = true,
      safeId = "XA0000123456789",
      isAnIndividual = true,
      individual = Some(BusinessPartnerRecord.Individual("Bill", None, "Jones", "1990-01-01")),
      organisation = None,
      isAnAgent = true,
      isAnASAgent = true,
      utr = Some(utr),
      agentReferenceNumber = Some("ZARN0001391"),
      addressDetails = BusinessPartnerRecord.UkAddress(
        addressLine1 = "10 Old Street",
        addressLine2 = None,
        addressLine3 = None,
        addressLine4 = None,
        postalCode = "AA11AA",
        countryCode = "GB"
      ),
      contactDetails = Some(BusinessPartnerRecord.ContactDetails()),
      agencyDetails = Some(
        AgencyDetails(
          agencyName = Some("Old Name"),
          agencyAddress = None,
          agencyEmail = None,
          agencyTelephone = None,
          supervisoryBody = None,
          membershipNumber = None,
          evidenceObjectReference = None,
          updateDetailsStatus = None,
          amlSupervisionUpdateStatus = None,
          directorPartnerUpdateStatus = None,
          acceptNewTermsStatus = None,
          reriskStatus = None
        )
      ),
      suspensionDetails = None,
      id = None
    )

    "all request parameters are valid" should {
      "return CREATED when the BPR exists" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val existingRecord = businessPartnerRecord("1234567890")

        await(repo.store(existingRecord, session.planetId))

        val result =
          HipStub.etmpRegistrationServices(
            idType = "UTR",
            idValue = "1234567890",
            regime = "ITSA",
            transmittingSystemHeader = Some("HIP"),
            originatingSystemHeader = Some("MDTP"),
            correlationIdHeader = Some("f0bd1f32-de51-45cc-9b18-0520d6e3ab1a"),
            receiptDateHeader = Some("2025-01-30T23:59:59Z")
          )

        result should haveStatus(CREATED)
        result should haveValidJsonBody(
          haveProperty[JsObject]("success", not be empty)
        )
      }

      "return UnprocessableEntity with code 002 No match found" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val existingRecord = businessPartnerRecord("1234567890")

        await(repo.store(existingRecord, session.planetId))

        val result =
          HipStub.etmpRegistrationServices(
            idType = "UTR",
            idValue = "1234567899",
            regime = "ITSA",
            transmittingSystemHeader = Some("HIP"),
            originatingSystemHeader = Some("MDTP"),
            correlationIdHeader = Some("f0bd1f32-de51-45cc-9b18-0520d6e3ab1a"),
            receiptDateHeader = Some("2025-01-30T23:59:59Z")
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"002","text":"No match found""")
      }
    }

    "request headers are invalid" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result =
          HipStub.etmpRegistrationServices(
            idType = "UTR",
            idValue = "1234567890",
            regime = "ITSA",
            transmittingSystemHeader = Some("INVALID"),
            originatingSystemHeader = Some("MDTP"),
            correlationIdHeader = Some("f0bd1f32-de51-45cc-9b18-0520d6e3ab1a"),
            receiptDateHeader = Some("2025-01-30T23:59:59Z")
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"001","text":"Request could not be processed""")
      }
    }
    "request body is invalid" should {
      "return 422 Unprocessable Entity" in {
        given session: AuthenticatedSession = SignIn.signInAndGetSession()

        val result =
          HipStub.etmpRegistrationServices(
            idType = "UTR",
            idValue = "1234567890",
            regime = "INVALID",
            transmittingSystemHeader = Some("HIP"),
            originatingSystemHeader = Some("MDTP"),
            correlationIdHeader = Some("f0bd1f32-de51-45cc-9b18-0520d6e3ab1a"),
            receiptDateHeader = Some("2025-01-30T23:59:59Z")
          )

        result should haveStatus(UNPROCESSABLE_ENTITY)
        result.json.toString should include("""code":"001","text":"Request could not be processed""")
      }
    }
  }

}
