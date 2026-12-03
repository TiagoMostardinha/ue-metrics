package pt.ulr.probe.core.schema

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.networknt.schema.JsonSchema
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** US-001 (contract AC-001..AC-003): Kotlin records and schema/v1 must agree on every shared example. */
class SchemaExamplesTest {
    private val schemaDir = File(System.getProperty("repoRoot"), "schema/v1")
    private val mapper = ObjectMapper()
    private val schemaNode: JsonNode = mapper.readTree(File(schemaDir, "record.schema.json"))
    private val factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
    private val recordSchema: JsonSchema = factory.getSchema(schemaNode)

    private fun examples(sub: String): List<File> =
        File(schemaDir, "examples/$sub").listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }
            .also { assertTrue("no examples in $sub", it.isNotEmpty()) }


    @Test
    fun `every valid record example passes the JSON Schema`() {
        for (f in examples("valid")) {
            val errors = recordSchema.validate(mapper.readTree(f))
            assertTrue("${f.name}: $errors", errors.isEmpty())
        }
    }

    @Test
    fun `every valid record example round-trips through the Kotlin records`() {
        for (f in examples("valid")) {
            val text = f.readText()
            val record = RecordCodec.decode(text)
            val reEncoded = RecordCodec.encode(record)
            assertEquals(f.name, normalize(Json.parseToJsonElement(text)), normalize(Json.parseToJsonElement(reEncoded)))
        }
    }

    @Test
    fun `every invalid example is rejected by both the JSON Schema and the Kotlin codec`() {
        for (f in examples("invalid")) {
            val errors = recordSchema.validate(mapper.readTree(f))
            assertTrue("${f.name} passed the JSON Schema", errors.isNotEmpty())
            try {
                RecordCodec.decode(f.readText())
                fail("${f.name} was accepted by RecordCodec")
            } catch (expected: InvalidRecordException) {
                // rejected as required
            }
        }
    }


    @Test
    fun `test outcome enum in Kotlin matches the schema enum`() {
        val schemaCodes = schemaNode["\$defs"]["outcome"]["enum"].map { it.asText() }
        assertEquals(schemaCodes, Outcome.entries.map { it.name })
    }

    /** Compares numbers by value so 2205000 and 2205000.0 are equal. */
    private fun normalize(e: JsonElement): Any? = when (e) {
        is JsonNull -> null
        is JsonObject -> e.mapValues { normalize(it.value) }
        is JsonArray -> e.map { normalize(it) }
        is JsonPrimitive -> when {
            e.isString -> e.content
            e.booleanOrNull != null -> e.booleanOrNull
            else -> e.doubleOrNull
        }
    }
}
