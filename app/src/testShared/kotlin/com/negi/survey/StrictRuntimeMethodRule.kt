package com.negi.survey

import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** Must be the outermost rule so unsupported strict methods cannot prepare a model or activity. */
class StrictRuntimeMethodRule(
    private val strict: () -> Boolean,
    private val supported: (Description) -> Boolean,
    private val record: (String) -> Unit,
) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            if (strict() && !supported(description)) {
                val message = "STRICT_RUNTIME_REJECTED ${description.className}#${description.methodName}"
                record(message)
                throw AssumptionViolatedException(message)
            }
            base.evaluate()
        }
    }
}
