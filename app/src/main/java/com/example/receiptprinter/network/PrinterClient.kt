package com.example.receiptprinter.network

import com.example.receiptprinter.BuildConfig
import com.example.receiptprinter.proto.UserPrintRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

private val JSON = "application/json; charset=utf-8".toMediaType()

/**
 * Sends a [UserPrintRequest] to the printer-relay Cloud Function, which
 * publishes it to Pub/Sub on the app's behalf. See
 * cloud-function/printer-relay/README.md for how to deploy that function
 * and where PRINTER_RELAY_URL / PRINTER_RELAY_API_KEY come from
 * (local.properties -> BuildConfig, never committed to git).
 *
 * The Pub/Sub topic (`PrintRequest`) has a schema attached with JSON
 * encoding, so the body sent here must be proto3-JSON text matching that
 * schema's field names — not raw serialized protobuf bytes. See
 * [UserPrintRequest.toPubSubJson].
 */
class PrinterClient(
    private val relayUrl: String = BuildConfig.PRINTER_RELAY_URL,
    private val apiKey: String = BuildConfig.PRINTER_RELAY_API_KEY,
    private val client: OkHttpClient = OkHttpClient(),
) {
    sealed class SendResult {
        data class Success(val messageId: String?) : SendResult()
        data class Failure(val message: String) : SendResult()
    }

    suspend fun send(request: UserPrintRequest): SendResult = withContext(Dispatchers.IO) {
        if (relayUrl.isBlank() || apiKey.isBlank()) {
            return@withContext SendResult.Failure(
                "Set printerRelayUrl and printerRelayApiKey in local.properties, " +
                    "then rebuild (see cloud-function/printer-relay/README.md)."
            )
        }

        try {
            val body = request.toPubSubJson().toRequestBody(JSON)
            val httpRequest = Request.Builder()
                .url(relayUrl)
                .header("X-Api-Key", apiKey)
                .post(body)
                .build()

            client.newCall(httpRequest).execute().use { response ->
                val responseText = response.body?.string()
                if (response.isSuccessful) {
                    SendResult.Success(responseText)
                } else {
                    SendResult.Failure("HTTP ${response.code}: $responseText")
                }
            }
        } catch (e: Exception) {
            SendResult.Failure(e.message ?: "Unknown network error")
        }
    }
}

/**
 * Converts to the proto3 JSON encoding expected by the `PrintRequest`
 * Pub/Sub topic's attached schema: lowerCamelCase field names, enum as its
 * string name. Built by hand (via org.json, already on Android) instead of
 * protobuf's JsonFormat, since JsonFormat needs the full (non-lite)
 * protobuf runtime and this app uses protobuf-javalite to stay small.
 */
fun UserPrintRequest.toPubSubJson(): String {
    val json = JSONObject()
    json.put("userName", userName)
    json.put("ticketType", ticketType.name)
    json.put("header", header)
    json.put("listItems", JSONArray(listItemsList))
    return json.toString()
}

/** Small builder helper so callers don't have to touch the generated proto API directly. */
fun buildTodoPrintRequest(userName: String, header: String, items: List<String>): UserPrintRequest =
    UserPrintRequest.newBuilder()
        .setUserName(userName)
        .setTicketType(UserPrintRequest.TicketType.TODO)
        .setHeader(header)
        .addAllListItems(items)
        .build()
