package me.raddatz.veyq.core.http

import io.quarkus.jackson.JsonMapperBuilderCustomizer
import jakarta.inject.Singleton
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.deser.DeserializationProblemHandler
import tools.jackson.databind.exc.UnrecognizedPropertyException
import tools.jackson.databind.json.JsonMapper

/**
 * **A request body whose schema says `additionalProperties: false` refuses a field it does not name** — a malformed
 * request, `400 invalid_request` ([MismatchedInputExceptionMapper]: an [UnrecognizedPropertyException] is a
 * `MismatchedInputException`). The contract puts it on the generated model as `x-class-extra-annotation`, beside the
 * `additionalProperties: false` it enforces. Everywhere else Jackson keeps Quarkus' default and drops an unknown field.
 *
 * Narrow on purpose: a rotation's stage bodies carry wraps only (ADR 0115 decision 2), and a value field sent into one —
 * a member's name, an item-mark set — must not read as staged when it was dropped; the sender learns it at once.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class UnknownFieldsRefused

/** Installs [UnknownFieldsRefused]: Jackson asks a problem handler about every unknown field before it drops one. */
@Singleton
class UnknownFieldsRefusedCustomizer : JsonMapperBuilderCustomizer {
    override fun customize(builder: JsonMapper.Builder) {
        builder.addHandler(Refusal)
    }

    private object Refusal : DeserializationProblemHandler() {
        private fun readResolve(): Any = Refusal

        override fun handleUnknownProperty(
            ctxt: DeserializationContext, p: JsonParser, deserializer: ValueDeserializer<*>, beanOrClass: Any?, propertyName: String,
        ): Boolean {
            // A bean read through its constructor (every generated model) names its class; one read by setters, itself.
            val type = beanOrClass as? Class<*> ?: beanOrClass?.javaClass ?: return false
            if (!type.isAnnotationPresent(UnknownFieldsRefused::class.java)) return false
            throw UnrecognizedPropertyException.from(p, beanOrClass, propertyName, deserializer.knownPropertyNames)
        }
    }
}
