package de.opennoodle.gallery.buildlogic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenApiTest {
  private val files = OpenApi(
    """
    {"paths": {
      "/things/{id}": {
        "get": {"operationId": "getThing", "tags": ["Things (admin)"],
          "parameters": [
            {"name": "withX", "in": "query", "required": false, "schema": {"type": "boolean"}},
            {"name": "id", "in": "path", "required": true, "schema": {"type": "string", "format": "uuid"}}],
          "responses": {"200": {"content": {"application/json": {"schema": {"${'$'}ref": "#/components/schemas/Thing"}}}}}},
        "put": {"operationId": "updateThing", "tags": ["Things (admin)"], "responses": {"204": {}},
          "requestBody": {"content": {"application/json": {"schema": {"${'$'}ref": "#/components/schemas/Thing"}}}},
          "parameters": [{"name": "id", "in": "path", "required": true, "schema": {"type": "string"}}]}},
      "/upload": {"post": {"operationId": "upload", "tags": ["Things (admin)"], "responses": {"201": {}},
          "requestBody": {"content": {"multipart/form-data": {"schema": {}}}}}},
      "/sync/stream": {"post": {"operationId": "getSyncStream", "tags": ["Sync"], "responses": {"200": {}}}}},
     "components": {"schemas": {
      "Kind": {"type": "string", "enum": ["image", "live-photo", "3gp"]},
      "Level": {"type": "integer", "enum": [1, 2], "x-enum-varnames": ["One", "Two"]},
      "Things": {"type": "array", "items": {"${'$'}ref": "#/components/schemas/Thing"}},
      "Thing": {"type": "object", "required": ["id", "owner", "kind", "cover", "stack"], "properties": {
        "id": {"type": "string"},
        "owner": {"nullable": true, "allOf": [{"${'$'}ref": "#/components/schemas/Level"}]},
        "kind": {"${'$'}ref": "#/components/schemas/Kind"},
        "note": {"type": "string"},
        "album": {"type": "string", "nullable": true},
        "mode": {"type": "string", "enum": ["a"]},
        "free": {"type": "object", "additionalProperties": {"type": "integer"}},
        "any": {},
        "cover": {"type": ["string", "null"]},
        "stack": {"anyOf": [{"${'$'}ref": "#/components/schemas/Level"}, {"type": "null"}]},
        "tags": {"type": ["array", "null"], "items": {"type": ["string", "null"]}},
        "edit": {"anyOf": [{"type": "object", "properties": {"x": {"type": "number"}}}, {"type": "null"}]},
        "union": {"anyOf": [{"${'$'}ref": "#/components/schemas/Level"}, {"${'$'}ref": "#/components/schemas/Kind"}]}}}}}}
    """,
    "p",
  ).generate()

  private fun file(path: String) = files.getValue(path)

  private fun assertLine(line: String, path: String) =
    assertTrue("$line\nin\n${file(path)}", file(path).lines().any { it.trim().trimEnd(',') == line })

  @Test
  fun `required, optional and nullable fields have different types`() {
    assertLine("@SerialName(\"id\") val `id`: String", "p/model/Thing.kt")
    assertLine("@SerialName(\"owner\") val `owner`: Level? = null", "p/model/Thing.kt")
    assertLine("@SerialName(\"kind\") val `kind`: Kind", "p/model/Thing.kt")
    assertLine("@SerialName(\"note\") val `note`: String? = null", "p/model/Thing.kt")
    assertLine("@SerialName(\"album\") val `album`: Field<String> = Field.Absent", "p/model/Thing.kt")
    assertLine("@SerialName(\"mode\") val `mode`: ThingMode? = null", "p/model/Thing.kt")
    assertLine("@SerialName(\"free\") val `free`: Map<String, Long>? = null", "p/model/Thing.kt")
    assertLine("@SerialName(\"any\") val `any`: JsonElement? = null", "p/model/Thing.kt")
    assertTrue("a required null is sent", "ALWAYS)\n  @SerialName(\"owner\")" in file("p/model/Thing.kt"))
  }

  @Test
  fun `a null type of OpenAPI 3_1 is nullable`() {
    assertLine("@SerialName(\"cover\") val `cover`: String? = null", "p/model/Thing.kt")
    assertLine("@SerialName(\"stack\") val `stack`: Level? = null", "p/model/Thing.kt")
    assertLine("@SerialName(\"tags\") val `tags`: Field<List<String?>> = Field.Absent", "p/model/Thing.kt")
    assertLine("@SerialName(\"edit\") val `edit`: Field<ThingEdit> = Field.Absent", "p/model/Thing.kt")
    assertLine("@SerialName(\"union\") val `union`: JsonElement? = null", "p/model/Thing.kt")
    assertTrue("a required null is sent", "ALWAYS)\n  @SerialName(\"cover\")" in file("p/model/Thing.kt"))
  }

  @Test
  fun `enums keep the wire value`() {
    for (line in listOf("value class Kind(val value: String) {", "val Image = Kind(\"image\")", "val LivePhoto = Kind(\"live-photo\")", "val _3gp = Kind(\"3gp\")")) {
      assertLine(line, "p/model/Kind.kt")
    }
    assertLine("val One = Level(1)", "p/model/Level.kt")
    assertLine("value class ThingMode(val value: String) {", "p/model/Thing.kt")
    assertLine("typealias Things = List<Thing>", "p/model/Things.kt")
  }

  @Test
  fun `calls name their path, query and body`() {
    val api = "p/api/ThingsAdminApi.kt"
    assertLine("suspend fun `getThing`(`id`: String, `withX`: Boolean? = null): Thing = caller.fetch(", api)
    assertLine("path = listOf(\"things\", `id`)", api)
    assertLine("query = listOf(\"withX\" to `withX`)", api)
    assertLine("suspend fun `updateThing`(`id`: String, body: Thing): Unit = caller.send(", api)
    assertLine("body = caller.encode(body)", api)
  }

  @Test
  fun `calls that are not JSON are listed, not generated`() {
    assertEquals(
      listOf("\"upload\",", "\"getSyncStream\","),
      file("p/api/Skipped.kt").lines().map { it.trim() }.filter { it.startsWith("\"") },
    )
  }
}
