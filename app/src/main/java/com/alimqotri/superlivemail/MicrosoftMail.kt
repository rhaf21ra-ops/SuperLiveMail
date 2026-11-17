package com.alimqotri.superlivemail

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Properties
import java.util.concurrent.TimeUnit
import javax.mail.BodyPart
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.MimeMessage

object MicrosoftMail {
    const val DEFAULT_CLIENT_ID="0d33bf72-5e7c-4c88-861c-0ec795750c42"
    private const val AUTH="https://login.microsoftonline.com/consumers/oauth2/v2.0"
    private const val SCOPE="Mail.Read Mail.ReadWrite Mail.Send Calendars.ReadWrite offline_access"
    private val http=OkHttpClient.Builder().callTimeout(40,TimeUnit.SECONDS).build()
    data class DeviceCode(val code:String,val userCode:String,val verificationUri:String,val message:String,val interval:Int,val expires:Int)
    data class MailResult(val subject:String,val sender:String,val date:String,val body:String,val otp:String?,val rotatedRefreshToken:String?)
    private fun post(url:String, body:Map<String,String>):JSONObject {
        val b=FormBody.Builder(); body.forEach{(k,v)->b.add(k,v)}
        val req=Request.Builder().url(url).post(b.build()).build()
        http.newCall(req).execute().use { r -> val raw=r.body?.string().orEmpty(); if(!r.isSuccessful) throw IllegalStateException("Microsoft ${r.code}: ${safeError(raw)}"); return JSONObject(raw) }
    }
    private fun safeError(raw:String):String = try {
        val j=JSONObject(raw); val e=j.optJSONObject("error") ?: j
        val code=e.optString("error").takeIf{it.isNotBlank()}
        val description=e.optString("error_description").takeIf{it.isNotBlank()}
        val message=e.optString("message").takeIf{it.isNotBlank()}
        listOfNotNull(code,message,description).joinToString(" — ").take(1200).ifBlank{"تعذر إكمال طلب Microsoft"}
    } catch(_:Exception) { raw.take(600).ifBlank{"تعذر إكمال طلب Microsoft"} }

    suspend fun beginLogin(clientId:String=DEFAULT_CLIENT_ID)=withContext(Dispatchers.IO) {
        val j=post("$AUTH/devicecode",mapOf("client_id" to clientId,"scope" to SCOPE))
        DeviceCode(j.getString("device_code"),j.getString("user_code"),j.getString("verification_uri"),j.optString("message"),j.optInt("interval",5),j.optInt("expires_in",900))
    }
    suspend fun completeLogin(device:DeviceCode,clientId:String=DEFAULT_CLIENT_ID):String=withContext(Dispatchers.IO) {
        val end=System.currentTimeMillis()+device.expires*1000L; var wait=device.interval
        while(System.currentTimeMillis()<end) {
            delay(wait*1000L)
            try {
                val j=post("$AUTH/token",mapOf("grant_type" to "urn:ietf:params:oauth:grant-type:device_code","client_id" to clientId,"device_code" to device.code))
                val refresh=j.optString("refresh_token")
                if(refresh.isBlank()) throw IllegalStateException("Microsoft أكملت التفويض دون إصدار refresh_token. تأكد من الموافقة على صلاحية offline_access ثم أعد ربط الحساب.")
                return@withContext refresh
            }
            catch(e:Exception) { val m=e.message.orEmpty(); if(m.contains("authorization_pending")) continue; if(m.contains("slow_down")){wait+=5;continue}; throw e }
        }
        throw IllegalStateException("انتهت مهلة تسجيل الدخول")
    }
    // Direct Kotlin port of refresh_with_client() from reference/original_bot_8.py.
    private fun refresh(refresh:String,clientId:String):Pair<String,String?> {
        val cid=clientId.ifBlank{DEFAULT_CLIENT_ID}
        val attempts=listOf(
            mapOf("grant_type" to "refresh_token","client_id" to cid,"refresh_token" to refresh),
            mapOf("grant_type" to "refresh_token","client_id" to cid,"refresh_token" to refresh,"scope" to "offline_access"),
            mapOf("grant_type" to "refresh_token","client_id" to cid,"refresh_token" to refresh,"scope" to "https://graph.microsoft.com/Mail.Read offline_access"),
            mapOf("grant_type" to "refresh_token","client_id" to cid,"refresh_token" to refresh,"scope" to SCOPE)
        )
        var lastError:Exception?=null
        for(data in attempts) {
            try {
                val j=post("$AUTH/token",data)
                val access=j.optString("access_token")
                if(access.isBlank()) throw IllegalStateException("Microsoft لم يُرجع access_token")
                return access to j.optString("refresh_token").takeIf{it.isNotBlank()}
            } catch(e:Exception) {
                lastError=e
                // Continue exactly like the original Python helper, which tries all scopes.
            }
        }
        throw IllegalStateException("Refresh failed after all attempts: ${lastError?.message ?: "unknown error"}",lastError)
    }

    // Match the original bot's password flow: try Microsoft ROPC, then IMAP password.
    private fun passwordAccessToken(account:MailAccount):String {
        val cid=account.clientId.ifBlank{DEFAULT_CLIENT_ID}
        val j=post("$AUTH/token",mapOf(
            "grant_type" to "password",
            "client_id" to cid,
            "username" to account.email,
            "password" to account.password,
            "scope" to "https://graph.microsoft.com/Mail.Read offline_access"
        ))
        return j.optString("access_token").takeIf{it.isNotBlank()}
            ?: throw IllegalStateException("Microsoft لم يُرجع رمز وصول لتسجيل كلمة المرور")
    }

    suspend fun latest(account:MailAccount):MailResult=withContext(Dispatchers.IO) {
        var token:String?=null
        var rotated:String?=null
        var refreshError:Exception?=null
        var passwordFlowError:Exception?=null

        // A stored refresh token is preferred, matching the original bot.
        if(account.refreshToken.isNotBlank()) {
            try {
                val refreshed=refresh(account.refreshToken,account.clientId)
                token=refreshed.first
                rotated=refreshed.second
            } catch(e:Exception) {
                refreshError=e
                passwordFlowError=e
            }
        }

        // Keep the bot's ROPC fallback, but Microsoft may explicitly disable this grant.
        // AADSTS70003 is not a bad-password error: continue to IMAP/device-code options.
        if(token.isNullOrBlank() && account.password.isNotBlank()) {
            try { token=passwordAccessToken(account) }
            catch(e:Exception) {
                val detail=e.message.orEmpty()
                passwordFlowError=if(detail.contains("unsupported_grant_type",true) || detail.contains("AADSTS70003",true)) {
                    IllegalStateException("Microsoft رفضت طريقة تسجيل الدخول بكلمة المرور (ROPC) لهذا التطبيق/الحساب. استخدم تسجيل دخول Outlook برمز الجهاز، أو وفّر refresh_token صالحاً.",e)
                } else e
            }
        }

        // Try Graph with the available OAuth access token.
        if(!token.isNullOrBlank()) {
            val url="https://graph.microsoft.com/v1.0/me/messages?%24top=1&%24orderby=receivedDateTime%20desc&%24select=subject,from,receivedDateTime,body,bodyPreview"
            val req=Request.Builder().url(url).header("Authorization","Bearer $token").build()
            var graphError:Exception?=null
            http.newCall(req).execute().use { r ->
                val raw=r.body?.string().orEmpty()
                if(r.isSuccessful) {
                    val arr=JSONObject(raw).optJSONArray("value") ?: throw IllegalStateException("لم يُرجع Outlook قائمة رسائل")
                    if(arr.length()==0) throw IllegalStateException("صندوق البريد فارغ")
                    val m=arr.getJSONObject(0)
                    val from=m.optJSONObject("from")?.optJSONObject("emailAddress")
                    val content=m.optJSONObject("body")?.optString("content").orEmpty().ifBlank{m.optString("bodyPreview")}
                    val bodyType=m.optJSONObject("body")?.optString("contentType").orEmpty()
                    val plain=if(bodyType.equals("html",true)) htmlToText(content) else content
                    val sender=listOf(from?.optString("name").orEmpty(),from?.optString("address").orEmpty()).filter{it.isNotBlank()}.joinToString(" ")
                    val code=if(sender.contains("superlivellc.com",true) || m.optString("subject").contains("SuperLive",true)) extractOtp(plain) else null
                    val body=plain.take(3000).let{if(plain.length>3000) it+"\\n\\n... [تم اقتطاع النص]" else it}
                    return@withContext MailResult(m.optString("subject"),sender,m.optString("receivedDateTime"),body,code,rotated)
                }
                graphError=IllegalStateException("Graph ${r.code}: ${safeError(raw)}")
            }

            // Original bot fallback: same OAuth access token through IMAP XOAUTH2.
            try { return@withContext latestImapOAuth2(account,token,rotated) }
            catch(imapError:Exception) {
                if(account.password.isBlank()) throw IllegalStateException("${graphError?.message ?: "تعذر Graph"}؛ وفشل IMAP XOAUTH2 أيضاً: ${imapError.message}",imapError)
                passwordFlowError=IllegalStateException("${graphError?.message ?: "تعذر Graph"}؛ IMAP XOAUTH2: ${imapError.message}",imapError)
            }
        }

        // Last fallback: direct IMAP password authentication, as in the original bot.
        if(account.password.isNotBlank()) {
            try { return@withContext latestImapPassword(account) }
            catch(imapError:Exception) {
                val refreshDetail=refreshError?.message?.let{"؛ فشل refresh_token: $it"}.orEmpty()
                throw IllegalStateException("فشل جلب البريد. ${passwordFlowError?.message ?: "تعذر التفويض"}$refreshDetail؛ فشل IMAP بكلمة المرور: ${imapError.message}",imapError)
            }
        }
        throw IllegalStateException(passwordFlowError?.message ?: "لا يوجد تفويض صالح أو كلمة مرور محفوظة لهذا البريد")
    }

    private fun latestImapOAuth2(account:MailAccount,accessToken:String,rotated:String?):MailResult {
        val props=Properties().apply {
            put("mail.store.protocol","imaps"); put("mail.imaps.host","outlook.office365.com")
            put("mail.imaps.port","993"); put("mail.imaps.ssl.enable","true")
            put("mail.imaps.auth.mechanisms","XOAUTH2"); put("mail.imaps.auth.login.disable","true")
            put("mail.imaps.auth.plain.disable","true"); put("mail.imaps.sasl.enable","false")
            put("mail.imaps.connectiontimeout","20000"); put("mail.imaps.timeout","30000")
        }
        val store=Session.getInstance(props).getStore("imaps")
        try {
            store.connect("outlook.office365.com",993,account.email,accessToken)
            val folder=store.getFolder("INBOX"); folder.open(javax.mail.Folder.READ_ONLY)
            try {
                val count=folder.messageCount
                if(count<1) throw IllegalStateException("صندوق البريد الوارد فارغ")
                val msg=folder.getMessage(count)
                val subject=decodeHeader(msg.subject ?: "(بدون عنوان)")
                val sender=decodeHeader(msg.from?.joinToString(", ") ?: "غير معروف")
                val date=msg.sentDate?.toString() ?: msg.receivedDate?.toString().orEmpty()
                val body=extractText(msg).trim().ifBlank{"(لا يوجد نص)"}
                val otp=if(sender.contains("superlivellc.com",true)||subject.contains("SuperLive",true)) extractOtp(body) else null
                return MailResult(subject,sender,date,body,otp,rotated)
            } finally { folder.close(false) }
        } finally { try{store.close()}catch(_:Exception){} }
    }

    private fun latestImapPassword(account:MailAccount):MailResult {
        val props=Properties().apply {
            put("mail.store.protocol","imaps")
            put("mail.imaps.host","outlook.office365.com")
            put("mail.imaps.port","993")
            put("mail.imaps.ssl.enable","true")
            put("mail.imaps.connectiontimeout","20000")
            put("mail.imaps.timeout","30000")
            put("mail.imaps.auth.mechanisms","PLAIN LOGIN")
        }
        val session=Session.getInstance(props)
        val store=session.getStore("imaps")
        try {
            store.connect("outlook.office365.com",993,account.email,account.password)
            val folder=store.getFolder("INBOX")
            folder.open(javax.mail.Folder.READ_ONLY)
            try {
                val count=folder.messageCount
                if(count<1) throw IllegalStateException("صندوق البريد الوارد فارغ")
                val msg=folder.getMessage(count)
                val subject=decodeHeader(msg.subject ?: "(بدون عنوان)")
                val sender=decodeHeader(msg.from?.joinToString(", ") ?: "غير معروف")
                val date=msg.sentDate?.toString() ?: msg.receivedDate?.toString().orEmpty()
                val body=extractText(msg).trim().ifBlank{"(لا يوجد نص)"}
                val otp=if(sender.contains("superlivellc.com",true) || subject.contains("SuperLive",true)) extractOtp(body) else null
                return MailResult(subject,sender,date,body.take(3000).let{if(body.length>3000) it+"\n\n... [تم اقتطاع النص]" else it},otp,null)
            } finally { folder.close(false) }
        } finally { try { store.close() } catch(_:Exception){} }
    }

    private fun decodeHeader(value:String):String = try {
        javax.mail.internet.MimeUtility.decodeText(value)
    } catch(_:Exception) { value }

    private fun extractText(part:Part):String {
        if(part.isMimeType("text/plain")) return part.content?.toString().orEmpty()
        if(part.isMimeType("text/html")) return htmlToText(part.content?.toString().orEmpty())
        if(part.isMimeType("multipart/*")) {
            val multi=part.content as? Multipart ?: return ""
            var html=""
            for(i in 0 until multi.count) {
                val child=multi.getBodyPart(i)
                if(javax.mail.Part.ATTACHMENT.equals(child.disposition,true)) continue
                val text=extractText(child)
                if(text.isNotBlank()) {
                    if(child.isMimeType("text/plain")) return text
                    if(html.isBlank()) html=text
                }
            }
            return html
        }
        return ""
    }

    private fun htmlToText(input:String):String = input
        .replace(Regex("(?is)<(script|style).*?</\\1>")," ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>"),"\n")
        .replace(Regex("<[^>]+>")," ")
        .replace("&nbsp;"," ").replace("&amp;","&").replace("&lt;","<")
        .replace("&gt;",">").replace("&quot;","\"")
        .replace(Regex("[\\t ]+")," ").trim()

    fun extractOtp(body:String):String? {
        val cues=listOf("أدخل هذا الرمز","رمز","verification code","enter this code","one-time code")
        if(cues.none{body.contains(it,true)}) return null
        return Regex("(?<!\\d)(\\d{4,8})(?!\\d)").find(body)?.groupValues?.get(1)
    }
}
