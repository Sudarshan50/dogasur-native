package com.anonymous.bleunlock.services

import android.content.Context
import com.anonymous.bleunlock.domain.interfaces.Logger
import java.io.File
import org.json.JSONObject

/**
 * The durable rider intent — one of the three persisted facts (decision 1). It
 * survives process death: a `STOPPING` intent resumes with precedence on
 * relaunch, without ever claiming the lock actually engaged.
 *
 * Written atomically (temp file + rename) on every commit.
 */
class IntentJournal(
    context: Context,
    private val logger: Logger,
) {
    enum class Intent { STARTING, HOLDING, STOPPING }

    /** A mutating command journaled BEFORE dispatch, so an ambiguous outcome is never inferred after death. */
    data class Actuation(
        val op: String,
        val intentRevision: Long,
        val linkEpoch: Long,
        val operationID: Long,
        val atUtc: Long,
    )

    data class Record(
        val rideID: String,
        val deviceID: String,
        val deviceName: String,
        val startedAt: Long,
        val intent: Intent,
        val intentRevision: Long,
        val actuation: Actuation?,
    )

    private val file = File(context.filesDir, "ride-intent.json")

    @Volatile
    var current: Record? = null
        private set

    /**
     * True when the on-disk record could not be parsed. The file is preserved;
     * restore is skipped (fail closed) but new commits still work.
     */
    @Volatile
    var broken = false
        private set

    @Synchronized
    fun load(): Record? {
        if (current != null) return current
        if (!file.exists()) return null
        current = try {
            val json = JSONObject(file.readText())
            val actuationJson = json.optJSONObject("actuation")
            Record(
                rideID = json.getString("rideID"),
                deviceID = json.getString("deviceID"),
                deviceName = json.getString("deviceName"),
                startedAt = json.getLong("startedAt"),
                intent = Intent.valueOf(json.getString("intent")),
                intentRevision = json.getLong("intentRevision"),
                actuation = actuationJson?.let {
                    Actuation(
                        op = it.getString("op"),
                        intentRevision = it.getLong("intentRevision"),
                        linkEpoch = it.getLong("linkEpoch"),
                        operationID = it.getLong("operationID"),
                        atUtc = it.getLong("atUtc"),
                    )
                },
            )
        } catch (error: Exception) {
            // Fail closed: the unreadable record is preserved for forensics and
            // never silently replaced by "no intent".
            broken = true
            logger.error("intent journal: unreadable (${error.message}) — restore skipped, file preserved")
            return null
        }
        return current
    }

    /** Commits a new intent revision BEFORE any mutating write may be dispatched for it. Throws if the commit is not durable. */
    @Synchronized
    fun commit(rideID: String, deviceID: String, deviceName: String, startedAt: Long, intent: Intent, intentRevision: Long): Record {
        val record = Record(rideID, deviceID, deviceName, startedAt, intent, intentRevision, current?.actuation)
        persist(record)
        logger.info("intent journal: $intent rev=$intentRevision ride=$rideID")
        return record
    }

    /** Journals a possible actuation before its dispatch (stop commands). Throws if not durable. */
    @Synchronized
    fun journalActuation(op: String, linkEpoch: Long, operationID: Long) {
        val record = current ?: return
        val actuation = Actuation(op, record.intentRevision, linkEpoch, operationID, System.currentTimeMillis())
        persist(record.copy(actuation = actuation))
        logger.info("intent journal: possible actuation $op rev=${actuation.intentRevision} epoch=$linkEpoch op=$operationID")
    }

    @Synchronized
    fun clearActuation() {
        val record = current ?: return
        if (record.actuation != null) persist(record.copy(actuation = null))
    }

    /** The ride is fully closed — nothing survives. */
    @Synchronized
    fun clear() {
        current = null
        try {
            if (file.exists()) file.delete()
        } catch (error: Exception) {
            logger.warn("intent journal: could not delete (${error.message})")
        }
        logger.info("intent journal: cleared")
    }

    /** Atomic persist: temp file + rename, result checked. No fallback that could truncate the live file. */
    private fun persist(record: Record) {
        val json = JSONObject()
            .put("rideID", record.rideID)
            .put("deviceID", record.deviceID)
            .put("deviceName", record.deviceName)
            .put("startedAt", record.startedAt)
            .put("intent", record.intent.name)
            .put("intentRevision", record.intentRevision)
        record.actuation?.let {
            json.put(
                "actuation",
                JSONObject()
                    .put("op", it.op)
                    .put("intentRevision", it.intentRevision)
                    .put("linkEpoch", it.linkEpoch)
                    .put("operationID", it.operationID)
                    .put("atUtc", it.atUtc),
            )
        }
        try {
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(json.toString())
            check(temp.renameTo(file)) { "rename failed" }
            current = record
        } catch (error: Exception) {
            // Never acknowledge a transition whose commit is not durable.
            logger.error("intent journal: persist failed (${error.message})")
            throw JournalPersistException("intent journal: could not durably commit ${record.intent} (${error.message})")
        }
    }
}

class JournalPersistException(message: String) : Exception(message)
