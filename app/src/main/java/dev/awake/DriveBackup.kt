package dev.awake

import androidx.core.content.edit
import android.app.Activity
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Settings backup to your Google Drive, in Awake's own hidden app folder (appDataFolder: only Awake can see it, and it
 * doesn't use your Drive's visible files). Signing in uses Google's authorization API, which recognises Awake by its
 * package name and signing key, as registered in a Google Cloud project (an Android OAuth client; no key in the app).
 *
 * How often: [DriveFrequency]. "On change" backs up a couple of minutes after you stop changing settings.
 */
object DriveBackup {
    private const val SCOPE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
    private const val SCOPE_EMAIL = "email"
    private const val FILE = "awake-settings.json"
    private const val WORK_PERIODIC = "drive-backup-periodic"
    private const val WORK_CHANGE = "drive-backup-change"
    private const val STATE = "awake_state"
    private const val OLDER = "driveOlderWaiting"

    /** A sign-in that needs you (consent, or Google forgot it): only the app can show that, not a background backup. */
    class NeedsSignIn : Exception("Sign in to Google again")

    /** One Drive operation at a time (a scheduled backup and "Back up now" could otherwise both create the file). */
    private val lock = Mutex()

    private val request = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(SCOPE_APPDATA), Scope(SCOPE_EMAIL))).build()

    fun lastBackup(c: Context) = c.getSharedPreferences(STATE, Context.MODE_PRIVATE).getLong("lastDriveBackup", 0)
    fun lastError(c: Context) = c.getSharedPreferences(STATE, Context.MODE_PRIVATE).getString("lastDriveError", null)
    private fun setResult(c: Context, error: String?) {
        c.getSharedPreferences(STATE, Context.MODE_PRIVATE).edit {
            putString("lastDriveError", error)
            if (error == null) { putLong("lastDriveBackup", System.currentTimeMillis()); remove(OLDER) }
        }
    }

    /**
     * Drive holds a backup from before this sign-in (Awake was reinstalled, this is a new phone, or you had signed out). Nothing is
     * backed up by itself until you've restored it or tapped "Back up now", or a fresh install would replace it with
     * its own empty settings.
     */
    fun olderWaiting(c: Context) = c.getSharedPreferences(STATE, Context.MODE_PRIVATE).getBoolean(OLDER, false)

    /**
     * From the app's start: keep the schedule in step with the sign-in and frequency (however they change: the picker,
     * a restore, signing in or out), and back up after changes.
     */
    fun start(context: Context) {
        val app = context.applicationContext
        val scope = CoroutineScope(Dispatchers.Default)
        scope.launch {
            SettingsStore.flow.map { it.driveAccount.isNotEmpty() to it.driveFrequency }.distinctUntilChanged()
                .collect { schedule(app) }
        }
        scope.launch {
            // What a backup holds: not Caffeinate's moment-to-moment state, the account or the Island's one-time secret.
            SettingsStore.flow.map { it.copy(keepOn = false, timerEndsAt = 0, driveAccount = "", islandSecret = "") }
                .distinctUntilChanged()
                .drop(1) // what's there at start isn't a change
                .collect {
                    val s = SettingsStore.value
                    if (s.driveAccount.isNotEmpty() && s.driveFrequency == DriveFrequency.ON_CHANGE) backupSoon(app)
                }
        }
    }

    /** The earlier backup is restored (or gone): backing up can go on by itself. */
    private fun chosen(c: Context) = c.getSharedPreferences(STATE, Context.MODE_PRIVATE).edit { remove(OLDER) }

    /** Daily or weekly backups while signed in; nothing otherwise. */
    fun schedule(context: Context) {
        val s = SettingsStore.value
        val wm = WorkManager.getInstance(context)
        val days = when (s.driveFrequency) { DriveFrequency.DAILY -> 1L; DriveFrequency.WEEKLY -> 7L; DriveFrequency.ON_CHANGE -> 0L }
        if (s.driveAccount.isEmpty() || days == 0L) { wm.cancelUniqueWork(WORK_PERIODIC); return }
        wm.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<DriveBackupWorker>(days, TimeUnit.DAYS).setConstraints(online()).build())
    }

    /** A backup a couple of minutes from now; another change before then pushes it back (one upload for a burst). */
    private fun backupSoon(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_CHANGE, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<DriveBackupWorker>().setInitialDelay(2, TimeUnit.MINUTES).setConstraints(online()).build())
    }

    private fun online() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /**
     * Asks Google for access, from the app. Returns null when it's granted already, or the sign-in screen to show
     * (pass its result to [finishSignIn]).
     */
    suspend fun beginSignIn(activity: Activity): android.app.PendingIntent? {
        val r = withContext(Dispatchers.IO) { Tasks.await(Identity.getAuthorizationClient(activity).authorize(request)) }
        if (r.hasResolution()) return r.pendingIntent
        signedIn(activity, r)
        return null
    }

    suspend fun finishSignIn(activity: Activity, data: android.content.Intent?) {
        signedIn(activity, Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(data))
    }

    private suspend fun signedIn(context: Context, r: AuthorizationResult) {
        val token = r.accessToken ?: throw NeedsSignIn()
        val email = withContext(Dispatchers.IO) {
            JSONObject(http("GET", "https://www.googleapis.com/oauth2/v3/userinfo", token)).optString("email")
        }.ifEmpty { "your Google account" }
        val last = lastBackup(context)
        val older = isOlder(last, last == 0L && withContext(Dispatchers.IO) { findFile(token) } != null)
        // Before the account: saving that starts the scheduled backups, and the first one comes at once.
        context.getSharedPreferences(STATE, Context.MODE_PRIVATE).edit { putBoolean(OLDER, older) }
        SettingsStore.update { it.copy(driveAccount = email) }
        EventLog.add(LogKind.INFO, "Google Drive backup: signed in as $email" + if (older) ", found an earlier backup" else "")
        if (!older) backupNow(context)
    }

    /** Signs out: Google forgets Awake's access, and scheduled backups stop. The backup in Drive stays. */
    suspend fun signOut(context: Context) {
        // Off the main thread: getting the token waits for Google Play services.
        withContext(Dispatchers.IO) {
            runCatching { token(context) }.getOrNull()?.let { t ->
                runCatching { http("POST", "https://oauth2.googleapis.com/revoke?token=" + URLEncoder.encode(t, "UTF-8"), null) }
                // Also from Google Play services' cache, or signing in again soon would get the revoked token back.
                forget(context, t)
            }
        }
        SettingsStore.update { it.copy(driveAccount = "") } // (stops the scheduled backups, through start())
        WorkManager.getInstance(context).cancelUniqueWork(WORK_CHANGE)
        context.getSharedPreferences(STATE, Context.MODE_PRIVATE).edit { remove("lastDriveBackup").remove("lastDriveError").remove(OLDER) }
        EventLog.add(LogKind.INFO, "Google Drive backup: signed out")
    }

    /** Uploads the settings now (from the app's button or the scheduled work). Errors are kept for the app to show. */
    suspend fun backupNow(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        lock.withLock { runCatching { withToken(context) { t -> backup(t) } } }
            .also { r -> setResult(context, r.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }) }
    }

    private fun backup(t: String) {
        val body = SettingsStore.export()
        val id = findFile(t)
        if (id == null) {
            // Create it in the app folder (metadata first), then put the contents in.
            val created = http("POST", "https://www.googleapis.com/drive/v3/files?fields=id", t,
                JSONObject().put("name", FILE).put("parents", org.json.JSONArray().put("appDataFolder")).toString(), "application/json")
            upload(t, JSONObject(created).getString("id"), body)
        } else upload(t, id, body)
    }

    /** Replaces every setting with the one in Drive. False when there isn't a backup there yet. */
    suspend fun restore(context: Context): Result<Boolean> = withContext(Dispatchers.IO) {
        lock.withLock {
            runCatching {
                val json = withToken(context) { t ->
                    findFile(t)?.let { id -> http("GET", "https://www.googleapis.com/drive/v3/files/$id?alt=media", t) }
                }
                if (json == null) { chosen(context); return@runCatching false }
                if (!SettingsStore.import(context, json)) error("The backup in Drive couldn't be read")
                chosen(context)
                EventLog.add(LogKind.INFO, "Settings restored from Google Drive")
                true
            }
        }
    }

    /**
     * Runs [block] with an access token. If Google turns the token down (access removed in the Google account, or it
     * ran out early) it's dropped from Google Play services' cache and [block] tries once more with a fresh one; if
     * that needs you, it fails with [NeedsSignIn].
     */
    private fun <T> withToken(context: Context, block: (String) -> T): T {
        val t = token(context)
        return try { block(t) } catch (_: NeedsSignIn) {
            forget(context, t)
            block(token(context))
        }
    }

    /** Drops [t] from Google Play services' cache, so the next [token] is a fresh one. Not on the main thread. */
    private fun forget(context: Context, t: String) {
        runCatching {
            val request = ClearTokenRequest.builder().setToken(t).build()
            Tasks.await(Identity.getAuthorizationClient(context).clearToken(request), 30, TimeUnit.SECONDS)
        }
    }

    /** An access token without showing anything (it fails with [NeedsSignIn] if Google needs you to sign in again). */
    private fun token(context: Context): String {
        val r = Tasks.await(Identity.getAuthorizationClient(context).authorize(request), 30, TimeUnit.SECONDS)
        if (r.hasResolution()) throw NeedsSignIn()
        return r.accessToken ?: throw NeedsSignIn()
    }

    private fun findFile(token: String): String? {
        val q = URLEncoder.encode("name = '$FILE' and trashed = false", "UTF-8")
        // Newest first, in case there are ever two.
        val list = JSONObject(http("GET", "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&fields=files(id)" +
            "&orderBy=modifiedTime%20desc&q=$q", token))
        return list.optJSONArray("files")?.optJSONObject(0)?.optString("id")?.ifEmpty { null }
    }

    private fun upload(token: String, id: String, body: String) {
        http("PATCH", "https://www.googleapis.com/upload/drive/v3/files/$id?uploadType=media", token, body, "application/json")
    }

    private fun http(method: String, url: String, token: String?, body: String? = null, type: String? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            // HttpURLConnection has no PATCH: send it as POST with Google's override header.
            if (method == "PATCH") { c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", "PATCH") }
            else c.requestMethod = method
            c.connectTimeout = 20_000; c.readTimeout = 30_000
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "$type; charset=UTF-8")
                c.outputStream.use { it.write(body.toByteArray()) }
            } else if (method == "POST") { c.doOutput = true; c.setFixedLengthStreamingMode(0) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code == 401) throw NeedsSignIn()
            if (code !in 200..299) error("Google Drive said $code" + (runCatching {
                ": " + JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault("")))
            return text
        } finally { c.disconnect() }
    }
}

/** Whether a backup [found] in Drive at sign-in is an earlier one: nothing was backed up from here since signing in ([lastBackup] is 0). */
internal fun isOlder(lastBackup: Long, found: Boolean) = found && lastBackup == 0L

/** The scheduled backup (daily, weekly, or a couple of minutes after a change). */
class DriveBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        SettingsStore.init(applicationContext)
        if (SettingsStore.value.driveAccount.isEmpty() || DriveBackup.olderWaiting(applicationContext)) return Result.success()
        val r = DriveBackup.backupNow(applicationContext)
        val e = r.exceptionOrNull() ?: return Result.success()
        if (e is DriveBackup.NeedsSignIn) {
            EventLog.add(LogKind.WARN, "Google Drive backup: sign in again in Settings → Backup")
            return Result.success() // retrying won't help until you sign in
        }
        return if (runAttemptCount < 3) Result.retry() else Result.failure()
    }
}
