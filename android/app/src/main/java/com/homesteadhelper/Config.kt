package com.homesteadhelper

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The configuration layer (Stage A, 2026-12-30 —
 * the user's one-tree ruling; design of record:
 * heater-app/config-layer-inventory-and-design-
 * 2026-12-30.md).
 *
 * Every installation fact the app runs on — server
 * and seat URLs, the upload token, device addresses
 * and labels, the bank's shape, the policy fallback
 * defaults, the heater PIN — is read through here,
 * never from a literal at the use site. The values
 * come from the install's config document
 * (schema hh-config/1), designated at installation:
 * on-device, or fetched from a remote server the
 * installer designates, and cached on device.
 *
 * STAGE A DISCIPLINE: when no config document has
 * been seated yet, every accessor falls back to a
 * baked table that is EXACTLY the values the house
 * build ran on before this layer existed, so the
 * config-driven build behaves identically by
 * construction. Stage B seats the house's document
 * (remote through the server, the user's designation);
 * Stage C removes the fallback table.
 *
 * OFFLINE CONDITION (the user, binding): the working
 * copy is the on-device cache of the last good
 * document. A fetch is an opportunistic refresh,
 * never a requirement; its failure changes nothing.
 * Secrets in the document are envelope-encrypted at
 * rest with an AndroidKeyStore AES key (framework
 * JCA only; no AndroidX in this build).
 */
object Config {

    private const val FILE_NAME = "config.json"
    private const val KEY_ALIAS = "hh-config-key"
    private const val ENC_PREFIX = "enc:"

    @Volatile
    private var doc: JSONObject? = null

    /** Load the seated document, if one exists.
     *  Idempotent; safe to call from every entry
     *  point. A document that will not parse seats
     *  nothing — the fallback governs, never a
     *  half-read config. */
    fun init(ctx: Context) {
        if (doc != null) return
        try {
            val f = File(ctx.filesDir, FILE_NAME)
            if (f.exists()) {
                val raw = JSONObject(f.readText())
                doc = unwrapSecrets(raw)
            }
        } catch (e: Exception) {
            doc = null
        }
    }

    /** Seat a document on this device (the setup and
     *  seeding road): secret fields are wrapped
     *  before the file is written; the in-memory
     *  copy keeps the plain values. */
    fun saveDocument(ctx: Context, document: JSONObject) {
        val wrapped = wrapSecrets(document)
        File(ctx.filesDir, FILE_NAME)
            .writeText(wrapped.toString())
        doc = document
    }

    fun hasDocument(): Boolean = doc != null

    // ---------- server ----------

    private fun server(): JSONObject? =
        doc?.optJSONObject("server")

    fun uploadUrl(): String =
        server()?.optString("upload_url")
            ?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.UPLOAD_URL

    fun uploadToken(): String =
        server()?.optString("upload_token")
            ?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.UPLOAD_TOKEN

    /** The config endpoint: explicit in the
     *  document; until then, the standing derivation
     *  from the upload URL (the pre-layer behavior,
     *  preserved verbatim). */
    fun configUrl(): String =
        server()?.optString("config_url")
            ?.takeIf { it.isNotEmpty() }
            ?: uploadUrl().replace(
                "victron-upload-", "victron-config-")

    /** The sibling read endpoints, derived from the
     *  upload URL in exactly one place (they were
     *  string surgery at three use sites before this
     *  layer); a document may name them explicitly. */
    fun sightingsUrl(): String =
        server()?.optString("sightings_url")
            ?.takeIf { it.isNotEmpty() }
            ?: uploadUrl().replace(
                "victron-upload-", "victron-sightings-")

    fun bleSightingsUrl(): String =
        server()?.optString("ble_sightings_url")
            ?.takeIf { it.isNotEmpty() }
            ?: uploadUrl().replace(
                "victron-upload-", "ble-sightings-")

    fun feedUrl(): String =
        server()?.optString("feed_url")
            ?.takeIf { it.isNotEmpty() }
            ?: "https://example.com/" +
                "live.json"

    fun dashboardUrl(): String =
        server()?.optString("dashboard_url")
            ?.takeIf { it.isNotEmpty() }
            ?: "https://example.com/" +
                "dashboard"

    fun updateSeat(): String =
        server()?.optString("update_manifest_url")
            ?.takeIf { it.isNotEmpty() }
            ?: "https://example.com/" +
                "app-update/"

    // ---------- devices ----------

    private fun devices(): JSONObject? =
        doc?.optJSONObject("devices")

    private fun sensor(
        role: String
    ): JSONObject? {
        val arr = devices()?.optJSONArray("sensors")
            ?: return null
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            if (s.optString("role") == role) return s
        }
        return null
    }

    fun heaterMac(): String =
        devices()?.optJSONObject("heater")
            ?.optString("address")
            ?.takeIf { it.isNotEmpty() }
            ?: "00:00:00:00:00:10"

    fun heaterPin(): String =
        devices()?.optJSONObject("heater")
            ?.optString("pin")
            ?.takeIf { it.isNotEmpty() }
            ?: "0000"

    fun cabinMac(): String =
        sensor("indoor")?.optString("address")
            ?.takeIf { it.isNotEmpty() }
            ?: "00:00:00:00:00:30"

    fun cabinLabel(): String =
        sensor("indoor")?.optString("label")
            ?.takeIf { it.isNotEmpty() }
            ?: "TP357S cabin"

    fun outdoorMac(): String =
        sensor("outdoor")?.optString("address")
            ?.takeIf { it.isNotEmpty() }
            ?: "00:00:00:00:00:31"

    fun outdoorLabel(): String =
        sensor("outdoor")?.optString("label")
            ?.takeIf { it.isNotEmpty() }
            ?: "outdoor sensor"

    private fun victronAt(index: Int): JSONObject? {
        val arr = devices()?.optJSONArray("victron")
            ?: return null
        return if (index < arr.length())
            arr.optJSONObject(index) else null
    }

    fun homeVictronMac(): String =
        victronAt(0)?.optString("address")
            ?.takeIf { it.isNotEmpty() }
            ?: "00:00:00:00:00:20"

    fun cabin1VictronMac(): String =
        victronAt(1)?.optString("address")
            ?.takeIf { it.isNotEmpty() }
            ?: "00:00:00:00:00:21"

    fun trackerWatchMac(): String =
        devices()?.optString("tracker_watch_address")
            ?.takeIf { it.isNotEmpty() }
            ?: ""

    // ---------- bank ----------

    private fun bank(): JSONObject? =
        doc?.optJSONObject("bank")

    fun chargerCutoffV(): Double =
        bank()?.optDouble("charger_cutoff_v", 26.0)
            ?: 26.0

    fun chargerTargetV(): Double =
        bank()?.optDouble("charger_target_v", 28.8)
            ?: 28.8

    fun trueFullHighV(): Double =
        bank()?.optDouble("true_full_high_v", 29.2)
            ?: 29.2

    fun restingFullV(): Double =
        bank()?.optDouble("resting_full_v", 27.2)
            ?: 27.2

    /** The resting SoC curve, volts to percent,
     *  ascending — the document's table when seated,
     *  else the standing curve the house bank runs
     *  on (ChargeMath's, carried verbatim). */
    fun socCurve(): Array<Pair<Double, Double>> {
        val arr = bank()?.optJSONArray("soc_curve")
        if (arr != null && arr.length() >= 2) {
            val out = Array(arr.length()) { i ->
                val p = arr.optJSONArray(i)
                (p?.optDouble(0) ?: 0.0) to
                    (p?.optDouble(1) ?: 0.0)
            }
            return out
        }
        return arrayOf(
            24.00 to 0.0, 24.80 to 5.0, 25.60 to 10.0,
            26.00 to 20.0, 26.16 to 30.0, 26.32 to 40.0,
            26.40 to 50.0, 26.48 to 60.0, 26.56 to 70.0,
            26.64 to 80.0, 26.80 to 90.0, 27.20 to 100.0
        )
    }

    // ---------- policy fallback defaults ----------

    fun policyDayDefault(): Int =
        doc?.optJSONObject("policy")
            ?.optDouble("day_target_f", 71.0)?.toInt()
            ?: 71

    fun policyNightDefault(): Int =
        doc?.optJSONObject("policy")
            ?.optDouble("night_target_f", 68.0)?.toInt()
            ?: 68

    // ---------- the secrets envelope ----------
    //
    // Secret fields (server.upload_token,
    // devices.heater.pin, devices.victron[].key_hex)
    // are stored in the on-device file wrapped with
    // an AndroidKeyStore AES-GCM key, as
    // "enc:<base64 iv || ciphertext>". The wrap is
    // applied to a deep copy; the document in memory
    // and any document served from a designated
    // remote keep plain values (a remote document
    // travels HTTPS only — the design's rule).

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        val existing = ks.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing
        val gen = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or
                    KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(
                    KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                    KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun wrapValue(plain: String): String {
        if (plain.isEmpty() ||
            plain.startsWith(ENC_PREFIX)) return plain
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val blob = cipher.iv + ct
        return ENC_PREFIX + Base64.encodeToString(
            blob, Base64.NO_WRAP)
    }

    private fun unwrapValue(stored: String): String {
        if (!stored.startsWith(ENC_PREFIX)) return stored
        return try {
            val blob = Base64.decode(
                stored.substring(ENC_PREFIX.length),
                Base64.NO_WRAP)
            val iv = blob.copyOfRange(0, 12)
            val ct = blob.copyOfRange(12, blob.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, secretKey(),
                GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            // An unwrappable secret reads as absent;
            // the fallback governs. Never crash a
            // control cycle on the envelope.
            ""
        }
    }

    /** Deep-copy [o], transforming every secret field
     *  with [f]. The field paths are the schema's:
     *  server.upload_token, devices.heater.pin,
     *  devices.victron[].key_hex. */
    private fun mapSecrets(
        o: JSONObject, f: (String) -> String
    ): JSONObject {
        val copy = JSONObject(o.toString())
        copy.optJSONObject("server")?.let { s ->
            if (s.has("upload_token")) s.put(
                "upload_token", f(s.optString("upload_token")))
        }
        copy.optJSONObject("devices")?.let { d ->
            d.optJSONObject("heater")?.let { h ->
                if (h.has("pin")) h.put(
                    "pin", f(h.optString("pin")))
            }
            val v = d.optJSONArray("victron")
            if (v != null) {
                for (i in 0 until v.length()) {
                    val item = v.optJSONObject(i) ?: continue
                    if (item.has("key_hex")) item.put(
                        "key_hex", f(item.optString("key_hex")))
                }
            }
        }
        return copy
    }

    private fun wrapSecrets(o: JSONObject): JSONObject =
        mapSecrets(o) { wrapValue(it) }

    private fun unwrapSecrets(o: JSONObject): JSONObject =
        mapSecrets(o) { unwrapValue(it) }

    /** The document as a fresh seed would carry it —
     *  used by the setup surface to show what is
     *  seated (secrets redacted by the caller). */
    fun seatedRaw(): JSONObject? = doc

    // JSONArray import kept for the schema readers.
    @Suppress("unused")
    private fun schemaMarker(): JSONArray? = null
}
