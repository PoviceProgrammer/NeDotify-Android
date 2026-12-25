package ru.nedotify.app.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.Base64
import java.util.Locale

/** Earliest server deadline wins; CloudFront uses a different alphabet from base64url. */
fun streamExpiry(url:String,now:Long=System.currentTimeMillis()):Long {
    val httpUrl=url.toHttpUrlOrNull()
    val params=if(httpUrl==null)emptyList() else (0 until httpUrl.querySize).mapNotNull {i->
        val v=httpUrl.queryParameterValue(i) ?: return@mapNotNull null
        httpUrl.queryParameterName(i).lowercase(Locale.ROOT) to v
    }
    val expiryKeys=setOf("expire","expires","exp")
    val deadlines=params.filter {it.first in expiryKeys}.mapNotNull {secondsToMs(it.second)}.toMutableList()
    params.filter {it.first=="hdnts"}.forEach {(_,value)->
        value.split('~','&').forEach {token->
            val pair=token.split('=',limit=2)
            if(pair.size==2 && pair[0].lowercase(Locale.ROOT) in expiryKeys) {
                secondsToMs(pair[1])?.let(deadlines::add)
            }
        }
    }
    params.filter {it.first=="policy"}.forEach {(_,encoded)->
        val policy=runCatching {
            require(encoded.length<=32_768)
            val restored=encoded.replace(' ','+')
            val standard=restored.replace('-','+').replace('_','=').replace('~','/')
            val bytes=runCatching {Base64.getDecoder().decode(standard)}.getOrElse {Base64.getUrlDecoder().decode(restored)}
            JSONObject(String(bytes,Charsets.UTF_8))
        }.getOrNull()
        val policyDeadlines=policy?.optJSONArray("Statement")?.objects().orEmpty().mapNotNull {statement->
            secondsToMs(statement.optJSONObject("Condition")?.optJSONObject("DateLessThan")?.optString("AWS:EpochTime").orEmpty())
        }.toMutableList()
        policy?.optString("expires")?.let {secondsToMs(it)?.let(policyDeadlines::add)}
        policy?.optString("exp")?.let {secondsToMs(it)?.let(policyDeadlines::add)}
        // A malformed signed policy must not extend an otherwise long-lived URL.
        if(policyDeadlines.isEmpty())deadlines+=now+120_000 else deadlines+=policyDeadlines
    }
    return ((deadlines.minOrNull()?: (now+15*60_000))-60_000).coerceAtLeast(1)
}
private fun secondsToMs(raw:String):Long?=raw.toLongOrNull()?.takeIf {it>=0 && it<=Long.MAX_VALUE/1000}?.times(1000)
