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

import org.scalacheck.Gen
import play.api.libs.json.*

import java.time.{Instant, LocalDate}

case class SttAgentRecord(
  sttId: String,
  safeId: String,
  subsValidTo: LocalDate,
  contactName: String,
  telephoneNumber: String,
  mobileNumber: Option[String] = None,
  email: String,
  addressLine1: String,
  addressLine2: Option[String] = None,
  addressLine3: Option[String] = None,
  postcode: String,
  countryCode: String,
  id: Option[String] = None
) extends Record {

  override def uniqueKey: Option[String] = Some(SttAgentRecord.sttIdKey(sttId))
  override def lookupKeys: Seq[String] = Seq(SttAgentRecord.sttIdKey(sttId), SttAgentRecord.safeIdKey(safeId))
  override def withId(id: Option[String]): SttAgentRecord = copy(id = id)

  def subscriptionJson: JsObject =
    Json.toJsObject(this) - "id" - "sttId" - "safeId" - "subsValidTo"

  def responseJson: JsObject = Json.obj(
    "success" -> (subscriptionJson ++ Json.obj(
      "subsValidTo"    -> subsValidTo,
      "processingDate" -> Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
    ))
  )

  def knownFacts(arn: String, planetId: String): KnownFacts = {
    val enrolmentKey = EnrolmentKey.from("HMRC-STT-AGENT", "STTID" -> sttId)
    KnownFacts(enrolmentKey, enrolmentKey.identifiers, Seq(KnownFact("AgentReferenceNumber", arn)), Some(planetId))
  }
}

object SttAgentRecord extends RecordUtils[SttAgentRecord] {

  import Validator.*

  private val countryCodes = UserValidator(None).Common.countryCodes - "UK"

  def sttIdKey(value: String): String = s"sttId:$value"
  def safeIdKey(value: String): String = s"safeId:$value"

  given formats: OFormat[SttAgentRecord] = Json.format[SttAgentRecord]
  given RecordMetaData[SttAgentRecord] = RecordMetaData[SttAgentRecord]
  given TakesKey[SttAgentRecord, String] = TakesKey(value => Seq(sttIdKey(value)))
  given TakesKey[SttAgentRecord, SafeId] = TakesKey(value => Seq(safeIdKey(value.value)))
  given RecordUtils[SttAgentRecord] = this

  val validate: Validator[SttAgentRecord] = Validator(
    check(_.sttId.matches("^XASTT[0-9]{10}$"), "Invalid STT ID"),
    check(_.safeId.lengthMinMaxInclusive(1, 15), "Invalid SAFE ID"),
    check(_.contactName.lengthMinMaxInclusive(1, 40), "Invalid contactName"),
    check(_.telephoneNumber.lengthMinMaxInclusive(1, 24), "Invalid telephoneNumber"),
    check(_.mobileNumber.lengthMinMaxInclusive(1, 24), "Invalid mobileNumber"),
    check(
      r => r.email.lengthMinMaxInclusive(1, 132) && r.email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$"),
      "Invalid email"
    ),
    check(_.addressLine1.lengthMinMaxInclusive(1, 60), "Invalid addressLine1"),
    check(_.addressLine2.lengthMinMaxInclusive(1, 40), "Invalid addressLine2"),
    check(_.addressLine3.lengthMinMaxInclusive(1, 40), "Invalid addressLine3"),
    check(_.postcode.lengthMinMaxInclusive(1, 10), "Invalid postcode"),
    check(r => countryCodes.contains(r.countryCode), "Invalid countryCode")
  )

  private val requestFields = Set(
    "contactName",
    "telephoneNumber",
    "mobileNumber",
    "email",
    "addressLine1",
    "addressLine2",
    "addressLine3",
    "postcode",
    "countryCode"
  )

  def fromRequest(json: JsValue, safeId: String, sttId: String): JsResult[SttAgentRecord] =
    json.validate[JsObject].flatMap { body =>
      if !body.keys.subsetOf(requestFields) then JsError("Unexpected subscription fields")
      else
        (body ++ Json.obj(
          "safeId"      -> safeId,
          "sttId"       -> sttId,
          "subsValidTo" -> LocalDate.of(9999, 12, 31)
        )).validate[SttAgentRecord].flatMap { record =>
          validate(record).fold(errors => JsError(errors.mkString(", ")), _ => JsSuccess(record))
        }
    }

  override val gen: Gen[SttAgentRecord] = for {
    sttId     <- Generator.sttIdGen
    safeId    <- Generator.safeIdGen
    telephone <- Generator.ukPhoneNumber
    email     <- Generator.emailGen
    address   <- Generator.address4Lines35Gen
    postcode  <- Generator.postcode
  } yield SttAgentRecord(
    sttId = sttId,
    safeId = safeId,
    contactName = "John Smith",
    telephoneNumber = telephone,
    countryCode = "GB",
    addressLine1 = address.line1,
    addressLine2 = Some(address.line2),
    addressLine3 = Some(address.line3),
    postcode = postcode,
    email = email,
    subsValidTo = LocalDate.of(9999, 12, 31)
  )

  override val sanitizers: Seq[Update] = Seq.empty
}
