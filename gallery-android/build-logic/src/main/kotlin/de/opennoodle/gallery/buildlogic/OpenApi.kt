package de.opennoodle.gallery.buildlogic

import groovy.json.JsonSlurper

private typealias Node = Map<String, Any?>

@Suppress("UNCHECKED_CAST")
private fun Any?.node(): Node = this as? Node ?: emptyMap()

private fun Any?.list(): List<Any?> = this as? List<Any?> ?: emptyList()

/**
 * OpenAPI 3.1 writes null as a type of its own: `type: [T, "null"]`, or `anyOf` one schema and `{type: "null"}`. Here that is T
 * with 3.0's `nullable`, which is what the rest of this reads.
 */
private fun unnull(schema: Node): Node {
  val type = schema["type"]
  if (type is List<*> && "null" in type) {
    val rest = type.filter { it != "null" }
    return schema + mapOf("type" to (rest.singleOrNull() ?: rest), "nullable" to true)
  }
  val choices = schema["anyOf"].list().map { it.node() }
  val value = choices.filter { it["type"] != "null" }
  if (choices.size == 2 && value.size == 1) return (schema - "anyOf") + unnull(value.single()) + ("nullable" to true)
  return schema
}

/**
 * Kotlin models and calls for the server's API, from the OpenAPI document.
 *
 * Written for this spec instead of using OpenAPI Generator, whose Kotlin output gives an absent and a null field the same
 * value and turns an enum value it does not know into a failure or a placeholder that cannot be sent back. Both would need
 * replaced templates, which is most of what is here, and the spec uses little of the standard: objects, references, arrays,
 * string and integer enums.
 *
 * - Enum: a value class over the wire value, so a value from a newer server is kept and can be sent back.
 * - Optional and nullable: `Field<T>`, which is absent, null or a value. Optional only, or nullable only: `T?`. Nullable is 3.0's
 *   `nullable` or 3.1's null type ([unnull]).
 * - Not generated: calls that are not JSON in and out ([SKIPPED]); those belong to the upload, image and sync code.
 */
class OpenApi(specText: String, private val packageName: String) {
  private val spec = JsonSlurper().parseText(specText).node()
  private val schemas = spec["components"].node()["schemas"].node().mapValues { it.value.node() }
  private val models = "$packageName.model"
  private val nested = linkedMapOf<String, String>()

  /** Path under the source root to content. */
  fun generate(): Map<String, String> = buildMap {
    val modelFolder = models.replace('.', '/')
    for ((name, schema) in schemas) put("$modelFolder/$name.kt", modelFile(name, schema))
    putAll(apiFiles())
  }

  // Models

  private fun modelFile(name: String, schema: Node): String {
    nested.clear()
    val body = declaration(name, schema)
    return buildString {
      append("// Generated from open-api/immich-openapi-specs.json by build-logic's OpenApi.\n")
      append("@file:Suppress(\"DEPRECATION\", \"unused\", \"RedundantSuppression\")\n\npackage $models\n\n")
      for (import in listOf("de.opennoodle.gallery.core.rest.Field") +
        listOf("EncodeDefault", "ExperimentalSerializationApi", "SerialName", "Serializable", "json.JsonElement", "json.JsonObject")
          .map { "kotlinx.serialization.$it" }) append("import $import\n")
      append("\n$body")
      for (inner in nested.values) append("\n$inner")
    }
  }

  private fun declaration(name: String, schema: Node): String = when {
    "enum" in schema -> enumClass(name, schema)
    schema["type"] == "object" && "properties" in schema -> dataClass(name, schema)
    else -> "typealias $name = ${type(schema, name)}\n"
  }

  private fun enumClass(name: String, schema: Node): String {
    val wireType = if (schema["type"] == "integer") "Int" else "String"
    val names = schema["x-enum-varnames"].list()
    val used = mutableSetOf<String>()
    val constants = schema["enum"].list().mapIndexed { i, value ->
      var constant = enumConstant(names.getOrNull(i) ?: value)
      while (!used.add(constant)) constant += "_"
      constant to if (wireType == "Int") "$value" else literal("$value")
    }
    return buildString {
      append("@Serializable\n@JvmInline\nvalue class $name(val value: $wireType) {\n")
      append("  /** False for a value this version of the app does not know. */\n  val isKnown: Boolean get() = this in known\n\n")
      append("  override fun toString(): String = ${if (wireType == "Int") "value.toString()" else "value"}\n\n  companion object {\n")
      for ((constant, value) in constants) append("    val $constant = $name($value)\n")
      append("    val known: Set<$name> get() = setOf(${constants.joinToString { it.first }})\n  }\n}\n")
    }
  }

  private fun enumConstant(value: Any?): String {
    val words = "$value".split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
    val name = words.joinToString("") { it.replaceFirstChar(Char::uppercase) }.ifEmpty { "Empty" }
    // "known" and "Companion" are taken by the class itself.
    return (if (name[0].isDigit() || name == "Companion") "_$name" else name).let { if ("$value".startsWith("-")) "Minus$it" else it }
  }

  private fun dataClass(name: String, schema: Node): String {
    val required = schema["required"].list().toSet()
    val properties = schema["properties"].node().mapValues { unnull(it.value.node()) }
    if (properties.isEmpty()) return "typealias $name = JsonObject\n"
    var needsOptIn = false
    // Kotlin wants arguments without a default first only for readability; order stays the spec's.
    val fields = properties.map { (key, property) ->
      val base = type(property, name + key.replaceFirstChar(Char::uppercase).filter(Char::isLetterOrDigit))
      val nullable = property["nullable"] == true
      buildString {
        if (nullable && key in required) {
          // Sent even when null; read as null when an older server lacks it.
          append("  @EncodeDefault(EncodeDefault.Mode.ALWAYS)\n")
          needsOptIn = true
        }
        append("  @SerialName(${literal(key)}) val ${property(key)}: ")
        append(
          when {
            key in required && !nullable -> base
            key !in required && nullable -> "Field<$base> = Field.Absent"
            else -> "$base? = null"
          },
        )
        append(",\n")
      }
    }
    return buildString {
      if (needsOptIn) append("@OptIn(ExperimentalSerializationApi::class)\n")
      append("@Serializable\n${if (fields.size > 250) "class" else "data class"} $name(\n${fields.joinToString("")})\n")
    }
  }

  private fun type(raw: Node, inlineName: String): String {
    val schema = unnull(raw)
    (schema["\$ref"] as String?)?.let { return it.substringAfterLast('/') }
    schema["allOf"].list().singleOrNull()?.let { return type(it.node(), inlineName) }
    if ("enum" in schema || (schema["type"] == "object" && "properties" in schema)) {
      nested[inlineName] = declaration(inlineName, schema)
      return inlineName
    }
    return when (schema["type"]) {
      "string" -> "String"
      "boolean" -> "Boolean"
      "integer" -> "Long"
      "number" -> "Double"
      "array" -> "List<${nullableItem(schema["items"].node(), inlineName + "Item")}>"
      "object" -> schema["additionalProperties"].let { values ->
        if (values is Map<*, *>) "Map<String, ${nullableItem(values.node(), inlineName + "Value")}>" else "JsonObject"
      }
      else -> "JsonElement" // {} and anyOf
    }
  }

  private fun nullableItem(schema: Node, name: String) = type(schema, name) + if (unnull(schema)["nullable"] == true) "?" else ""

  // Calls

  private class Operation(val id: String, val method: String, val path: String, val node: Node)

  private fun apiFiles(): Map<String, String> {
    val operations = spec["paths"].node().flatMap { (path, methods) ->
      methods.node().map { (method, node) -> Operation(node.node()["operationId"] as String, method.uppercase(), path, node.node()) }
    }
    val (json, other) = operations.partition { isJson(it) }
    val files = json.groupBy { it.node["tags"].list().first().toString() }.map { (tag, calls) ->
      val name = tag.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }.joinToString("") { it.replaceFirstChar(Char::uppercase) } + "Api"
      "$name.kt" to apiClass(name, calls)
    }.toMap()
    val skipped = buildString {
      append("package $packageName.api\n\n/** Operations that are not JSON in and out. */\nval SKIPPED: Set<String> = setOf(\n")
      for (operation in other) append("  \"${operation.id}\",\n")
      append(")\n")
    }
    return (files + ("Skipped.kt" to skipped)).mapKeys { "$packageName.api".replace('.', '/') + "/" + it.key }
  }

  private fun isJson(operation: Operation): Boolean {
    val request = operation.node["requestBody"].node()["content"].node()
    val responses = operation.node["responses"].node().filterKeys { it.startsWith("2") }.values
    val content = responses.flatMap { it.node()["content"].node().keys }
    return operation.id !in streaming && request.keys.all { it == JSON } && content.all { it == JSON }
  }

  private fun apiClass(name: String, operations: List<Operation>): String = buildString {
    append("// Generated from open-api/immich-openapi-specs.json by build-logic's OpenApi.\n")
    append("@file:Suppress(\"DEPRECATION\", \"unused\", \"RedundantSuppression\")\n\npackage $packageName.api\n\n")
    append("import de.opennoodle.gallery.core.rest.ApiCaller\nimport $models.*\nimport kotlinx.serialization.json.JsonElement\n")
    append("import kotlinx.serialization.json.JsonObject\n\n")
    append("class $name(private val caller: ApiCaller) {\n")
    append(operations.joinToString("\n") { call(it) })
    append("}\n")
  }

  private fun call(operation: Operation): String {
    val parameters = operation.node["parameters"].list().map { it.node() }.sortedBy { it["required"] != true }
    val body = operation.node["requestBody"].node()["content"].node()[JSON].node()["schema"]?.node()
    val bodyType = body?.let { type(it, "JsonElement") }
    val success = operation.node["responses"].node().filterKeys { it.startsWith("2") }.values.first().node()
    val responseType = success["content"].node()[JSON].node()["schema"]?.node()?.let { type(it, "JsonElement") }

    val arguments = parameters.filter { it["required"] == true }.map { "${property(it["name"])}: ${parameterType(it)}" } +
      listOfNotNull(bodyType?.let { "body: $it" }) +
      parameters.filter { it["required"] != true }.map { "${property(it["name"])}: ${parameterType(it)}? = null" }

    val path = operation.path.split('/').filter { it.isNotEmpty() }.joinToString(", ") { segment ->
      if (!segment.startsWith('{')) return@joinToString literal(segment)
      val name = segment.trim('{', '}')
      val isText = parameterType(parameters.first { it["name"] == name }) == "String"
      property(name) + if (isText) "" else ".toString()"
    }
    val query = parameters.filter { it["in"] == "query" }
    return buildString {
      append("  suspend fun ${property(operation.id)}(${arguments.joinToString()})")
      append(if (responseType == null) ": Unit = caller.send(\n" else ": $responseType = caller.fetch(\n")
      append("    method = \"${operation.method}\",\n    path = listOf($path),\n")
      if (query.isNotEmpty()) {
        append("    query = listOf(")
        append(query.joinToString { "${literal("${it["name"]}")} to ${property(it["name"])}" })
        append("),\n")
      }
      if (bodyType != null) append("    body = caller.encode(body),\n")
      append("  )\n")
    }
  }

  private fun parameterType(parameter: Node): String {
    val schema = unnull(parameter["schema"].node())
    // Enums declared in place in a parameter are sent as their plain value.
    if ("enum" in schema) return if (schema["type"] == "integer") "Int" else "String"
    if (schema["type"] == "array" && "enum" in schema["items"].node()) return "List<String>"
    return type(schema, "JsonElement")
  }

  private fun property(name: Any?): String = "`${"$name".replace(Regex("[^A-Za-z0-9_]"), "_")}`"

  private fun literal(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""

  private companion object {
    const val JSON = "application/json"

    /** Answers are streams or redirects although the document says nothing about a body. */
    val streaming = setOf("getSyncStream", "redirectOAuthToMobile")
  }
}
