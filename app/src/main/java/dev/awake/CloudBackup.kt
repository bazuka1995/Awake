package dev.awake

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor

/**
 * Android's Auto Backup to your Google account (rules in res/xml), with Awake's own on/off switch.
 * Android decides when it runs (about daily, idle, charging, on Wi-Fi) and which account it goes to.
 * Runs in a stripped-down process, so it reads the settings file directly rather than through [SettingsStore].
 */
class CloudBackupAgent : BackupAgent() {
    override fun onFullBackup(data: FullBackupDataOutput) {
        if (!CloudBackup.enabled(this)) return // switched off: send nothing
        super.onFullBackup(data)
        getSharedPreferences("awake_state", MODE_PRIVATE).edit().putLong("lastCloudBackup", System.currentTimeMillis()).apply()
    }

    override fun onRestoreFinished() {
        // Restored on a new phone or after a reinstall: Caffeinate (and its timer) belonged to that moment, so start off.
        getSharedPreferences("awake", MODE_PRIVATE).edit().putBoolean("keepOn", false).putLong("timerEndsAt", 0).commit()
    }

    // Key/value backup isn't used (fullBackupOnly), but these must exist.
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) {}
    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) {}
}

object CloudBackup {
    fun enabled(context: Context) = context.getSharedPreferences("awake", Context.MODE_PRIVATE).getBoolean("cloudBackup", true)

    /** When Google last took a backup of Awake (0: not since this install). */
    fun lastBackup(context: Context) = context.getSharedPreferences("awake_state", Context.MODE_PRIVATE).getLong("lastCloudBackup", 0)

    /** Android's backup page, where you turn on Google backup and choose the account. */
    fun openSystemSettings(context: Context) {
        val tries = listOf(
            Intent("com.google.android.gms.backup.ACTION_BACKUP_SETTINGS"),
            Intent().setClassName("com.google.android.gms", "com.google.android.gms.backup.component.BackupSettingsActivity"),
            Intent("android.settings.BACKUP_AND_RESET_SETTINGS"),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        )
        for (i in tries) {
            if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
    }
}
