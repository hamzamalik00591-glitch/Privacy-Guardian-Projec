package com.example.privacyguardian.security.audit

import com.example.privacyguardian.data.local.dao.AuditLogDao
import com.example.privacyguardian.data.local.entities.AuditActor
import com.example.privacyguardian.data.local.entities.AuditLogEntity
import com.example.privacyguardian.security.encryption.KeystoreCipher
import javax.inject.Inject
import javax.inject.Singleton

/** Transparent, encrypted record of every user-visible action and every agent action. */
@Singleton
class AuditLogger @Inject constructor(
    private val auditLogDao: AuditLogDao,
    private val cipher: KeystoreCipher
) {
    suspend fun log(
        actor: AuditActor,
        action: String,
        targetPackage: String? = null,
        details: String? = null
    ) {
        runCatching {
            auditLogDao.insert(
                AuditLogEntity(
                    actor = actor,
                    action = action,
                    targetPackage = targetPackage,
                    encryptedDetails = details?.let { cipher.encrypt(it) },
                    timestamp = System.currentTimeMillis()
                )
            )
        }
        // Audit failures must never crash a user action; the action itself has already succeeded.
    }
}
