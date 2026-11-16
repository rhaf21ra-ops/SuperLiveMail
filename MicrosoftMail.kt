package com.alimqotri.superlivemail

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object MicrosoftMail {
    const val DEFAULT_CLIENT_ID="0d33bf72-5e7c-4c88-861c-0ec795750c42"
    private const val AUTH="https://login.microsoftonline.com/consumers/oauth2/v2.0"
    private const val SCOPE="https://graph.microsoft.com/Mail.Read offline_access"
    private val http=OkHttpClient.Builder().callTimeout(40,TimeUnit.SECONDS).build()
    data class DeviceCode(val code:String,val userCode:String,val verificationUri:String,val message:String,val interval:Int,val expires:Int)
    data class MailResult(val subject:String,val sender:String,val date:String,val body:String,val otp:String?,val rotatedRefreshToken:String?)
    private fun post(url:String, body:Map<String,String>):JSONObject {
        val b=FormBody.Builder(); body.forEach{(k,v)->b.add(k,v)}
        val req=Request.Builder().url(url).post(b.build()).build()
        http.newCall(req).execute().use { r -> val raw=r.body?.string().orEmpty(); if(!r.isSuccessful) throw IllegalStateException("Microsoft ${r.code}: $raw"); return JSONObject(raw) }
    }
    suspend fun beginLogin(clientId:String=DEFAULT_CLIENT_ID)=withContext(Dispatchers.IO) {
        val j=post("$AUTH/devicecode",mapOf("client_id" to clientId,"scope" to SCOPE))
        DeviceCode(j.getString("device_code"),j.getString("user_code"),j.getString("verification_uri"),j.optString("message"),j.optInt("interval",5),j.optInt("expires_in",900))
    }
    suspend fun completeLogin(device:DeviceCode,clientId:String=DEFAULT_CLIENT_ID):String=withContext(Dispatchers.IO) {
        val end=System.currentTimeMillis()+device.expires*1000L; var wait=device.interval
        while(System.currentTimeMillis()<end) {
            delay(wait*1000L)
            try { val j=post("$AUTH/token",mapOf("grant_type" to "urn:ietf:params:oauth:grant-type:device_code","client_id" to clientId,"device_code" to device.code)); return@withContext j.getString("refresh_token") }
            catch(e:Exception) { val m=e.message.orEmpty(); if(m.contains("authorization_pending")) continue; if(m.contains("slow_down")){wait+=5;continue}; throw e }
        }
        throw IllegalStateException("انتهت مهلة تسجيل الدخول")
    }
    private fun refresh(refresh:String,clientId:String):Pair<String,String?> {
        val j=post("$AUTH/token",mapOf("grant_type" to "refresh_token","client_id" to clientId.ifBlank{DEFAULT_CLIENT_ID},"refresh_token" to refresh))
        return j.getString("access_token") to j.optString("refresh_token").takeIf{it.isNotBlank()}
    }
    suspend fun latest(account:MailAccount):MailResult=withContext(Dispatchers.IO) {
        require(account.refreshToken.isNotBlank()){"لا يوجد تفويض محفوظ لهذا البريد"}
        val (token,rotated)=refresh(account.refreshToken,account.clientId)
        val url="https://graph.microsoft.com/v1.0/me/messages?\$top=1&\$orderby=receivedDateTime%20desc&\$select=subject,from,receivedDateTime,body,bodyPreview"
        val req=Request.Builder().url(url).header("Authorization","Bearer $token").build()
        http.newCall(req).execute().use { r ->
            val raw=r.body?.string().orEmpty(); if(!r.isSuccessful) throw IllegalStateException("Graph ${r.code}: $raw")
            val arr=JSONObject(raw).optJSONArray("value") ?: throw IllegalStateException("لا توجد رسائل")
            if(arr.length()==0) throw IllegalStateException("صندوق البريد فارغ")
            val m=arr.getJSONObject(0); val from=m.optJSONObject("from")?.optJSONObject("emailAddress")
            val content=m.optJSONObject("body")?.optString("content").orEmpty().ifBlank{m.optString("bodyPreview")}
            val plain=content.replace(Regex("(?is)<script.*?</script>|<style.*?</style>")," ").replace(Regex("<[^>]+>")," ").replace("&nbsp;"," ").replace(Regex("\\s+")," ").trim()
            val sender=from?.optString("address").orEmpty()
            val code=if(sender.equals("noreply@superlivellc.com",true) && m.optString("subject").contains("Super",true)) extractOtp(plain) else null
            MailResult(m.optString("subject"),sender,m.optString("receivedDateTime"),plain,code,rotated)
        }
    }
    fun extractOtp(body:String):String? {
        val cues=listOf("أدخل هذا الرمز","رمز","verification code","enter this code","one-time code")
        if(cues.none{body.contains(it,true)}) return null
        return Regex("(?<!\\d)(\\d{4,8})(?!\\d)").find(body)?.groupValues?.get(1)
    }
}
