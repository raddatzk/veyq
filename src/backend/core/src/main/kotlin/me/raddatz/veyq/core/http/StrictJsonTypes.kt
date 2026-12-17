package me.raddatz.veyq.core.http

import io.quarkus.jackson.JsonMapperBuilderCustomizer
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.BeanDescription
import tools.jackson.databind.DeserializationConfig
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.MapperFeature
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.cfg.CoercionAction
import tools.jackson.databind.cfg.CoercionInputShape
import tools.jackson.databind.cfg.EnumFeature
import tools.jackson.databind.deser.ValueDeserializerModifier
import tools.jackson.databind.deser.std.DelegatingDeserializer
import tools.jackson.databind.deser.std.StdScalarDeserializer
import tools.jackson.databind.exc.MismatchedInputException
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.type.LogicalType
import jakarta.inject.Singleton
import java.time.Instant
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.UUID

/**
 * **A JSON value of the wrong type is a malformed request** — refused while Jackson binds it, as a
 * `MismatchedInputException`, which [MismatchedInputExceptionMapper] answers with the contract's `400 invalid_request`.
 *
 * Jackson's default coerces a scalar into the declared type: a number into a string field (`12345678` became the
 * capability tag `"12345678"`), `0` into a date-time (1970-01-01, then a domain refusal), an integer into a boolean or an
 * enum, a string into a number, `""` into an absent id. Every one is a request the contract forbids, answered past the boundary — the API
 * fuzzing's first run found about fifty (ADR 0091 decision 9). The generated clients never send one, so
 * refusing them changes nothing a client does. `MalformedRequestSliceTest` holds each mechanism.
 *
 * Like [NullElementsRefused] it is the mapper's default, so a JSON read that is no request is held to it too — the same
 * rule: nothing veyq writes and reads back relies on a coercion.
 *
 * **An integer is a value, not a spelling** ([WholeNumber]): JSON Schema's `integer` admits `2.0`, so every contract
 * that says `type: integer` does, and the API fuzzing's positive writes sent one to every integer field and got `400`
 * (ADR 0091 decision 9). A whole number binds whatever its spelling; a fraction, or a number past the field's type, is
 * refused while binding — neither truncated (Jackson's `ACCEPT_FLOAT_AS_INT`) nor wrapped around.
 */
@Singleton
class StrictJsonTypes : JsonMapperBuilderCustomizer {
    override fun customize(builder: JsonMapper.Builder) {
        builder.disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        builder.enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
        builder.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        val fail = CoercionAction.Fail
        builder.withCoercionConfig(LogicalType.Textual) {
            it.setCoercion(CoercionInputShape.Integer, fail)
                .setCoercion(CoercionInputShape.Float, fail)
                .setCoercion(CoercionInputShape.Boolean, fail)
        }
        builder.withCoercionConfig(LogicalType.Boolean) {
            it.setCoercion(CoercionInputShape.Integer, fail)
                .setCoercion(CoercionInputShape.Float, fail)
                .setCoercion(CoercionInputShape.String, fail)
        }
        builder.withCoercionConfig(LogicalType.Integer) {
            it.setCoercion(CoercionInputShape.String, fail)
                .setCoercion(CoercionInputShape.Float, fail)
                .setCoercion(CoercionInputShape.Boolean, fail)
        }
        builder.withCoercionConfig(LogicalType.Float) {
            it.setCoercion(CoercionInputShape.String, fail)
                .setCoercion(CoercionInputShape.Boolean, fail)
        }
        builder.withCoercionConfig(LogicalType.Enum) {
            it.setCoercion(CoercionInputShape.Integer, fail)
        }
        builder.withCoercionConfig(LogicalType.DateTime) {
            it.setCoercion(CoercionInputShape.Integer, fail)
                .setCoercion(CoercionInputShape.Float, fail)
                .setCoercion(CoercionInputShape.EmptyString, fail)
        }
        // `""` for a UUID (or another scalar read from a string) bound as null — an absent id where the contract says
        // `format: uuid`.
        builder.withCoercionConfig(LogicalType.OtherScalar) {
            it.setCoercion(CoercionInputShape.EmptyString, fail)
        }
        // The date-times read a number as an epoch timestamp on a path of their own, past the coercion config and
        // their leniency (measured: `0` still bound as 1970 with both set): they take a string only.
        builder.addModule(SimpleModule("veyq-date-times-are-strings").setDeserializerModifier(DateTimesAreStrings))
        // An id is a canonical UUID the id columns can hold ([StorableUuid]) — not Jackson's lenient UUID, which also
        // reads a 24-character base64 form and every version the database refuses.
        builder.addModule(SimpleModule("veyq-storable-uuids").addDeserializer(UUID::class.java, StorableUuid.Deserializer))
        builder.addModule(
            SimpleModule("veyq-whole-numbers")
                .addDeserializer(Int::class.javaObjectType, WholeNumber(Int::class.javaObjectType, Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()) { it.toInt() })
                .addDeserializer(Int::class.javaPrimitiveType, WholeNumber(Int::class.javaPrimitiveType!!, Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()) { it.toInt() })
                .addDeserializer(Long::class.javaObjectType, WholeNumber(Long::class.javaObjectType, Long.MIN_VALUE, Long.MAX_VALUE) { it })
                .addDeserializer(Long::class.javaPrimitiveType, WholeNumber(Long::class.javaPrimitiveType!!, Long.MIN_VALUE, Long.MAX_VALUE) { it }),
        )
    }

    private object DateTimesAreStrings : ValueDeserializerModifier() {
        private fun readResolve(): Any = DateTimesAreStrings
        private val dateTimes = setOf(OffsetDateTime::class.java, Instant::class.java)

        override fun modifyDeserializer(
            config: DeserializationConfig, beanDescRef: BeanDescription.Supplier, deserializer: ValueDeserializer<*>,
        ): ValueDeserializer<*> = if (beanDescRef.beanClass in dateTimes) StringOnly(deserializer) else deserializer
    }

    /**
     * An `Int` or `Long` from a JSON number whose value is whole and within the type — `2`, `2.0`, `2e0` alike. Anything
     * else is the `MismatchedInputException` of a malformed request: a fraction, a value past the type, a string or a
     * boolean (the coercions above refuse those for every other type; this deserializer stands in for Jackson's own
     * here, so it refuses them itself). A JSON `null` reads as Jackson's own does: absent for a boxed type, 0 for a
     * primitive one (which `src/backend/CLAUDE.md`'s `[integer, "null"]` + `@NotNull` idiom keeps out of required fields).
     */
    private class WholeNumber<T : Any>(
        type: Class<T>, private val min: Long, private val max: Long, private val of: (Long) -> T,
    ) : StdScalarDeserializer<T>(type) {
        private val primitive = type.isPrimitive

        // What a `DeserializationProblemHandler` answers instead of the refusal is typed `Object` by Jackson; it is cast
        // through the boxed class (a primitive `Class` casts nothing), a checked cast rather than an unchecked `as T`.
        private val boxed: Class<T> = type.kotlin.javaObjectType

        override fun deserialize(p: JsonParser, ctxt: DeserializationContext): T {
            val value: BigDecimal = when (p.currentToken()) {
                JsonToken.VALUE_NUMBER_INT -> BigDecimal(p.bigIntegerValue)
                JsonToken.VALUE_NUMBER_FLOAT -> p.decimalValue
                else -> return boxed.cast(ctxt.handleUnexpectedToken(handledType(), p))
            }
            val whole = value.signum() == 0 || value.stripTrailingZeros().scale() <= 0
            if (!whole || value < BigDecimal.valueOf(min) || value > BigDecimal.valueOf(max)) {
                return boxed.cast(ctxt.handleWeirdNumberValue(handledType(), p.numberValue, "not a whole number within the field's type"))
            }
            return of(value.toLong())
        }

        override fun getNullValue(ctxt: DeserializationContext): T? = if (primitive) of(0) else null
    }

    /**
     * A date-time from a string only, and only one a time column can hold ([STORABLE]): past it an `INSERT`/`UPDATE`
     * fails with error 1292 — a share's `expiresAt` in 2577 answered 500 while the columns were MariaDB's `TIMESTAMP`
     * (the API fuzzing's positive writes, ADR 0091 decision 9; inbox #509 made them `DATETIME`). Every date-time a request
     * carries is one the server stores or compares with a stored one, so the range is the request's too, and the
     * contract says so on each request date-time. Outside it is [DateTimeOutOfRange], the `422 date_time_out_of_range`
     * of a bound no date-time schema states — and so is an RFC 3339 offset past ±18:00, which `java.time` cannot read.
     */
    private class StringOnly(delegate: ValueDeserializer<*>) : DelegatingDeserializer(delegate) {
        override fun newDelegatingInstance(newDelegatee: ValueDeserializer<*>): ValueDeserializer<*> = StringOnly(newDelegatee)

        override fun deserialize(p: JsonParser, ctxt: DeserializationContext): Any? {
            if (p.currentToken().isNumeric) return ctxt.handleUnexpectedToken(handledType(), p)
            val text = p.string
            if (offsetPastJavaTime(text)) throw DateTimeOutOfRange(p, handledType())
            val value = _delegatee.deserialize(p, ctxt)
            val instant = when (value) {
                is OffsetDateTime -> value.toInstant()
                is Instant -> value
                else -> return value
            }
            if (instant !in STORABLE) throw DateTimeOutOfRange(p, handledType())
            return value
        }

        /** An RFC 3339 date-time whose numeric offset is past ±18:00: valid on the wire (the grammar allows ±23:59), but no
         *  `ZoneOffset` — refused as out of range rather than as a malformed string. */
        private fun offsetPastJavaTime(text: String?): Boolean {
            val m = RFC3339_OFFSET.matchEntire(text ?: return false) ?: return false
            val hours = m.groupValues[1].toInt()
            return hours > 18 || (hours == 18 && m.groupValues[2] != "00")
        }
    }

    private companion object {
        /**
         * What a `DATETIME` column holds as Hibernate writes it. The upper end is `DATETIME`'s own (9999-12-31, to the
         * millisecond the precision keeps). The lower end is not `DATETIME`'s 1000-01-01 but the Gregorian cutover:
         * Hibernate binds an `Instant` on MariaDB through `java.sql.Timestamp`, whose calendar is Julian before
         * 1582-10-15, so `1000-01-01T00:00:00Z` reaches the column as `0999-12-27` — refused, a 500 (measured).
         */
        val STORABLE = Instant.parse("1582-10-15T00:00:00Z")..Instant.parse("9999-12-31T23:59:59.999Z")

        /** RFC 3339's `date-time` with a numeric offset: its hour and minute. */
        val RFC3339_OFFSET = Regex("""\d{4}-\d{2}-\d{2}[Tt]\d{2}:\d{2}:\d{2}(?:\.\d+)?[+-](\d{2}):([0-5]\d)""")
    }
}

/**
 * A date-time a request may carry by its schema but no time column holds — before 1582-10-15T00:00:00Z, past
 * 9999-12-31T23:59:59.999Z, or with an offset past ±18:00 ([StrictJsonTypes]). A [MismatchedInputException], so whatever
 * reads a body with the mapper refuses it as before; on the wire [DateTimeOutOfRangeMapper] answers it `422`.
 */
class DateTimeOutOfRange(p: JsonParser, type: Class<*>) :
    MismatchedInputException(p, "outside the range a stored time holds", type)
