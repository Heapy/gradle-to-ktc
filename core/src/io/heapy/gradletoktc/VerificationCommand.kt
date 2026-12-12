package io.heapy.gradletoktc

import io.heapy.gradletoktc.model.Diagnostic
import io.heapy.gradletoktc.model.Severity
import io.heapy.gradletoktc.model.json
import io.heapy.gradletoktc.runtime.Migration
import io.heapy.gradletoktc.runtime.atomicWrite
import io.heapy.gradletoktc.runtime.child
import io.heapy.gradletoktc.verify.Verification
import io.heapy.gradletoktc.verify.Verifier
import kotlinx.serialization.Serializable

@Serializable
internal data class Outcome(
    val output: String,
    val verification: Verification,
    val diagnostics: List<Diagnostic>,
) {
    val success = verification.passed && diagnostics.none { it.severity == Severity.blocking }
}

internal fun verifyMigration(options: Options, migration: Migration): Int {
    migration.invalidateEvidence()
    val verification = Verifier(migration, options.offline).verify()
    val result = Outcome(migration.output.toString(), verification, migration.report.diagnostics)
    val report = migration.metadata.child("result.json")
    val serialized = json.encodeToString(result)
    report.atomicWrite(serialized)
    if (options.asJson) println(serialized)
    else {
        println("Compared ${verification.modules.size} modules. Evidence in $report")
        for (d in result.diagnostics) println("${d.severity} ${d.module} ${d.code} — ${d.message} ${d.suggestion}")
        for (d in verification.differences) println("${d.severity} ${d.module} ${d.code} — ${d.detail}")
        println(when {
            result.success -> "Migration checks passed."
            verification.passed -> "Measured checks passed. Blocking conversion diagnostics still need review."
            else -> "Migration incomplete. Review the failed checks and conversion diagnostics."
        })
    }
    return if (result.success) 0 else 1
}
