package com.redline.reprobe8.nano

import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

object MlKitToolSchemaMapper {

    fun toFunctionDeclaration(tool: NanoToolDeclaration): FunctionDeclaration =
        FunctionDeclaration(
            name = tool.name,
            description = tool.description,
            parameters = toFunctionSchema(tool.parametersSchema),
        )

    private val SUPPORTED_SCHEMA_KEYWORDS = setOf(
        "type",
        "description",
        "properties",
        "required",
        "items",
    )

    fun toFunctionSchema(schema: JsonObject): FunctionSchema {
        val unsupportedKeywords = schema.keys.filterNot { it in SUPPORTED_SCHEMA_KEYWORDS }
        if (unsupportedKeywords.isNotEmpty()) {
            throw NanoException(
                message = "Unsupported tool schema keyword(s): ${unsupportedKeywords.sorted().joinToString(", ")}",
            )
        }
        val type = schema.stringOrNull("type")
            ?: throw NanoException(message = "Unsupported tool schema type: missing")
        val description = schema.stringOrNull("description")
        return when (type) {
            "object" -> {
                val properties = (schema["properties"] as? JsonObject)?.mapValues { (_, value) ->
                    val propertySchema = value as? JsonObject
                        ?: throw NanoException(message = "Unsupported tool schema type: non-object property")
                    toFunctionSchema(propertySchema)
                }.orEmpty()
                val required = (schema["required"] as? JsonArray)?.mapNotNull { element ->
                    (element as? JsonPrimitive)?.contentOrNull
                }.orEmpty()
                FunctionSchema(
                    type = FunctionType.OBJECT,
                    description = description,
                    properties = properties,
                    required = required,
                )
            }

            "array" -> {
                val items = (schema["items"] as? JsonObject)
                    ?: throw NanoException(message = "Unsupported tool schema type: array without items")
                FunctionSchema(
                    type = FunctionType.ARRAY,
                    description = description,
                    items = toFunctionSchema(items),
                )
            }

            "string" -> FunctionSchema(type = FunctionType.STRING, description = description)
            "integer" -> FunctionSchema(type = FunctionType.INTEGER, description = description)
            "number" -> FunctionSchema(type = FunctionType.NUMBER, description = description)
            "boolean" -> FunctionSchema(type = FunctionType.BOOLEAN, description = description)
            else -> throw NanoException(message = "Unsupported tool schema type: $type")
        }
    }

    fun toJsonArguments(arguments: Map<String, FunctionArgValue>): String =
        JsonObject(arguments.mapValues { (_, value) -> toJsonElement(value) }).toString()

    fun toFunctionArgValues(argumentsJson: String): Map<String, FunctionArgValue> {
        if (argumentsJson.isBlank()) return emptyMap()
        val parsed = runCatching { Json.parseToJsonElement(argumentsJson) }.getOrNull() ?: return emptyMap()
        val obj = parsed as? JsonObject ?: return emptyMap()
        return obj.mapValues { (_, value) -> fromJsonElement(value) }
    }

    private fun toJsonElement(value: FunctionArgValue): JsonElement = when (value) {
        is FunctionArgValue.StringValue -> JsonPrimitive(value.value)
        is FunctionArgValue.IntValue -> JsonPrimitive(value.value)
        is FunctionArgValue.LongValue -> JsonPrimitive(value.value)
        is FunctionArgValue.DoubleValue -> JsonPrimitive(value.value)
        is FunctionArgValue.BoolValue -> JsonPrimitive(value.value)
        is FunctionArgValue.ListValue -> JsonArray(value.values.map { toJsonElement(it) })
        is FunctionArgValue.MapValue -> JsonObject(value.map.mapValues { (_, nested) -> toJsonElement(nested) })
    }

    private fun fromJsonElement(element: JsonElement): FunctionArgValue = when (element) {
        is JsonObject -> FunctionArgValue.MapValue(element.mapValues { (_, value) -> fromJsonElement(value) })
        is JsonArray -> FunctionArgValue.ListValue(element.map { fromJsonElement(it) })
        is JsonNull -> FunctionArgValue.StringValue("null")
        is JsonPrimitive -> when {
            element.isString -> FunctionArgValue.StringValue(element.content)
            element.booleanOrNull != null -> FunctionArgValue.BoolValue(element.booleanOrNull!!)
            element.intOrNull != null -> FunctionArgValue.IntValue(element.intOrNull!!)
            element.longOrNull != null -> FunctionArgValue.LongValue(element.longOrNull!!)
            element.doubleOrNull != null -> FunctionArgValue.DoubleValue(element.doubleOrNull!!)
            else -> FunctionArgValue.StringValue(element.content)
        }
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val element = this[key] ?: return null
        return runCatching { element.jsonPrimitive.contentOrNull }.getOrNull()
    }
}
