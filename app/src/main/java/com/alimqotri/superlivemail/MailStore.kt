package com.alimqotri.superlivemail

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject

data class MailAccount(val email:String, val password:String="", val refreshToken:String="", val clientId:String="")

class MailStore(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "secure_mail_store",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    fun accounts(): MutableList<MailAccount> {
        val a=JSONArray(prefs.getString("accounts","[]"))
        return MutableList(a.length()) { i -> val o=a.getJSONObject(i); MailAccount(o.optString("email"),o.optString("password"),o.optString("refreshToken"),o.optString("clientId")) }
    }
    fun save(list:List<MailAccount>) { val a=JSONArray(); list.forEach { a.put(JSONObject().put("email",it.email).put("password",it.password).put("refreshToken",it.refreshToken).put("clientId",it.clientId)) }; prefs.edit().putString("accounts",a.toString()).apply() }
    fun put(account:MailAccount) { val l=accounts(); val i=l.indexOfFirst{it.email.equals(account.email,true)}; if(i>=0) l[i]=account else l.add(account); save(l) }
    fun remove(email:String) { save(accounts().filterNot{it.email.equals(email,true)}) }
    fun setting(key:String, default:String="")=prefs.getString(key,default) ?: default
    fun setSetting(key:String,value:String)=prefs.edit().putString(key,value).apply()
}
