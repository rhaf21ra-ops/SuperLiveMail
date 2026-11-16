package com.alimqotri.superlivemail

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader

class MainActivity:AppCompatActivity() {
    private lateinit var store:MailStore
    private lateinit var root:LinearLayout
    private lateinit var status:TextView
    private lateinit var accountList:LinearLayout
    private val pickTxt=410
    private fun dp(v:Int)= (v*resources.displayMetrics.density).toInt()
    override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState); store=MailStore(this); render() }
    private fun render() {
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(18),dp(18),dp(24));setBackgroundColor(0xFFF7F8FA.toInt())}
        val scroll=ScrollView(this); scroll.addView(root); setContentView(scroll)
        root.addView(TextView(this).apply{text="SuperLive Mail";textSize=26f;setTextColor(0xFF14213D.toInt());gravity=Gravity.CENTER;setPadding(0,dp(8),0,dp(14))})
        root.addView(TextView(this).apply{text="إدارة حسابات Outlook وجلب رموز التحقق";textSize=14f;gravity=Gravity.CENTER;setTextColor(0xFF667085.toInt())})
        status=TextView(this).apply{text="جاهز";textSize=14f;setPadding(dp(12),dp(12),dp(12),dp(12));setTextColor(0xFF344054.toInt())}; root.addView(status)
        val actions=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        addButton(actions,"＋ إضافة حساب Outlook") { addAccountDialog() }
        addButton(actions,"📄 استيراد ملف TXT") { val i=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="text/plain";addCategory(Intent.CATEGORY_OPENABLE)};startActivityForResult(i,pickTxt) }
        addButton(actions,"⚙ الإعدادات") { settingsDialog() }
        root.addView(actions)
        root.addView(TextView(this).apply{text="الحسابات المحفوظة";textSize=19f;setTextColor(0xFF14213D.toInt());setPadding(0,dp(18),0,dp(8))})
        accountList=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};root.addView(accountList); refreshAccounts()
        root.addView(TextView(this).apply{text="مصمم التطبيق: علي المقطري";textSize=13f;gravity=Gravity.CENTER;setTextColor(0xFF667085.toInt());setPadding(0,dp(28),0,dp(8))})
    }
    private fun addButton(parent:LinearLayout,label:String,action:()->Unit) { parent.addView(Button(this).apply{text=label;isAllCaps=false;setOnClickListener{action()};layoutParams=LinearLayout.LayoutParams(-1,dp(52)).apply{bottomMargin=dp(7)}}) }
    private fun refreshAccounts() {
        accountList.removeAllViews(); val list=store.accounts()
        if(list.isEmpty()) accountList.addView(TextView(this).apply{text="لا توجد حسابات بعد. أضف حساباً أو استورد ملف TXT.";setPadding(dp(12),dp(12),dp(12),dp(12));setTextColor(0xFF667085.toInt())})
        list.forEachIndexed { index, a ->
            val card=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(15),dp(13),dp(15),dp(13));setBackgroundColor(0xFFFFFFFF.toInt());elevation=dp(2).toFloat();contentDescription="الحساب رقم ${index+1}: ${a.email}"}
            val heading=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            heading.addView(TextView(this).apply{text="#${index+1}";textSize=14f;setTextColor(0xFFFFFFFF.toInt());gravity=Gravity.CENTER;setBackgroundColor(0xFF2563EB.toInt());setPadding(dp(10),dp(6),dp(10),dp(6))})
            heading.addView(TextView(this).apply{text=a.email;textSize=15f;setTextColor(0xFF101828.toInt());setPadding(dp(10),0,0,0);maxLines=2})
            card.addView(heading)
            val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
            row.addView(Button(this).apply{text="جلب";isAllCaps=false;setOnClickListener{fetch(a)}} ,LinearLayout.LayoutParams(0,dp(48),1f))
            row.addView(Button(this).apply{text="إعادة ربط";isAllCaps=false;setOnClickListener{relink(a)}} ,LinearLayout.LayoutParams(0,dp(48),1.15f))
            row.addView(Button(this).apply{text="اختبار";isAllCaps=false;setOnClickListener{test(a)}} ,LinearLayout.LayoutParams(0,dp(48),0.85f))
            row.addView(Button(this).apply{text="حذف";isAllCaps=false;setOnClickListener{store.remove(a.email);refreshAccounts()}} ,LinearLayout.LayoutParams(0,dp(48),0.7f))
            card.addView(row); val lp=LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(12)};accountList.addView(card,lp)
        }
    }
    private fun addAccountDialog() {
        val email=EditText(this).apply{hint="البريد الإلكتروني";inputType= android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS}
        val client=EditText(this).apply{hint="Microsoft Client ID (اتركه فارغاً للافتراضي)";setText(MicrosoftMail.DEFAULT_CLIENT_ID)}
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),0,dp(18),0);addView(email);addView(client)}
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("إضافة حساب Outlook").setView(box).setNegativeButton("إلغاء",null).setPositiveButton("متابعة") { _,_->
            val e=email.text.toString().trim().lowercase(); val c=client.text.toString().trim().ifBlank{MicrosoftMail.DEFAULT_CLIENT_ID}
            if(!android.util.Patterns.EMAIL_ADDRESS.matcher(e).matches()){status.text="عنوان البريد غير صحيح";return@setPositiveButton}
            lifecycleScope.launch { try { status.text="جارٍ بدء تسجيل الدخول…"; val d=MicrosoftMail.beginLogin(c); androidx.appcompat.app.AlertDialog.Builder(this@MainActivity).setTitle("تسجيل الدخول إلى Microsoft").setMessage("افتح ${d.verificationUri} وأدخل الرمز:\n\n${d.userCode}\n\nثم وافق على الصلاحيات. سيكمل التطبيق تسجيل الدخول تلقائياً.").setPositiveButton("تم، أكملت الموافقة") { _,_-> lifecycleScope.launch { try { val rt=MicrosoftMail.completeLogin(d,c);store.put(MailAccount(e,refreshToken=rt,clientId=c));status.text="تم ربط الحساب بنجاح";refreshAccounts() } catch(x:Exception){status.text="فشل تسجيل الدخول: ${x.message}"} } }.setNegativeButton("إلغاء",null).show() } catch(x:Exception){status.text="خطأ: ${x.message}"} }
        }.show()
    }
    private fun relink(a:MailAccount) {
        lifecycleScope.launch {
            try {
                val client=a.clientId.ifBlank{MicrosoftMail.DEFAULT_CLIENT_ID}
                status.text="جارٍ إنشاء طلب تسجيل دخول جديد لـ ${a.email}…"
                val d=MicrosoftMail.beginLogin(client)
                androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("إعادة ربط حساب Microsoft")
                    .setMessage("افتح الرابط التالي وسجّل الدخول إلى الحساب نفسه:\n\n${d.verificationUri}\n\nرمز الجهاز:\n${d.userCode}\n\nبعد الموافقة اضغط «أكملت تسجيل الدخول».")
                    .setPositiveButton("أكملت تسجيل الدخول") { _, _ ->
                        lifecycleScope.launch {
                            try {
                                status.text="بانتظار موافقة Microsoft…"
                                val rt=MicrosoftMail.completeLogin(d,client)
                                if(rt.isBlank()) throw IllegalStateException("لم تُصدر Microsoft رمز refresh_token. أعد الموافقة على صلاحيات Mail.Read ثم حاول مجدداً.")
                                store.put(a.copy(refreshToken=rt,clientId=client))
                                status.text="تم تجديد ربط ${a.email} بنجاح"
                                refreshAccounts()
                            } catch(e:Exception) {
                                status.text="فشلت إعادة الربط: ${e.message}"
                            }
                        }
                    }
                    .setNegativeButton("إلغاء",null).show()
            } catch(e:Exception) {
                status.text="تعذر بدء إعادة الربط: ${e.message}"
            }
        }
    }
    private fun fetch(a:MailAccount) { lifecycleScope.launch { try {status.text="جارٍ جلب أحدث رسالة من ${a.email}…";val m=MicrosoftMail.latest(a);if(!m.rotatedRefreshToken.isNullOrBlank()) store.put(a.copy(refreshToken=m.rotatedRefreshToken));val text="الموضوع: ${m.subject}\nالمرسل: ${m.sender}\nالتاريخ: ${m.date}\n\n${m.body}"; if(m.otp!=null) {store.setSetting("pending_otp",m.otp); showMessage("تم العثور على رمز SuperLive",text+"\n\nرمز التحقق: ${m.otp}",m.otp)} else showMessage("آخر رسالة",text,null);status.text="اكتمل جلب الرسالة" } catch(x:Exception){status.text="تعذر جلب الرسالة: ${x.message}"} } }
    private fun showMessage(title:String,body:String,otp:String?) { val b=androidx.appcompat.app.AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton("إغلاق",null); if(otp!=null) b.setNeutralButton("نسخ الرمز") { _,_-> val cm=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager;cm.setPrimaryClip(android.content.ClipData.newPlainText("OTP",otp));Toast.makeText(this,"تم نسخ الرمز",Toast.LENGTH_SHORT).show() };b.show() }
    private fun test(a:MailAccount) { lifecycleScope.launch { try { MicrosoftMail.latest(a);status.text="التفويض صالح ويمكن قراءة الرسائل" }catch(e:Exception){status.text="فشل الفحص: ${e.message}"} } }
    private fun settingsDialog() {
        val pkg=EditText(this).apply{hint="اسم حزمة SuperLive (Package name)";setText(store.setting("target_package"))}
        val info=TextView(this).apply{text="الملء التلقائي يحتاج تفعيل خدمة إمكانية الوصول يدوياً. أدخل اسم حزمة SuperLive الصحيح حتى لا يكتب الرمز في تطبيق آخر.\n\nمصمم التطبيق: علي المقطري";setPadding(0,dp(8),0,dp(8))}
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),0,dp(18),0);addView(info);addView(pkg)}
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("الإعدادات — حول التطبيق").setView(box).setPositiveButton("حفظ") { _,_->store.setSetting("target_package",pkg.text.toString().trim());startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))}.setNeutralButton("إعدادات إمكانية الوصول") { _,_->startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))}.setNegativeButton("إغلاق",null).show()
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) { super.onActivityResult(requestCode,resultCode,data);if(requestCode==pickTxt&&resultCode==Activity.RESULT_OK&&data?.data!=null) importTxt(data.data!!) }
    private fun importTxt(uri:Uri) { try { val name=contentResolver.query(uri,null,null,null,null)?.use{c->if(c.moveToFirst()) c.getString(c.getColumnIndex(OpenableColumns.DISPLAY_NAME)) else "accounts.txt"}?:"accounts.txt"; val text=contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use(BufferedReader::readText); if(text.toByteArray().size>1024*1024) throw Exception("الملف أكبر من 1 ميغابايت")
        val map=linkedMapOf<String,MailAccount>();var invalid=0
        text.removePrefix("\uFEFF").lineSequence().forEach { line-> if(line.isBlank()) return@forEach; val p=if(line.contains("|")) line.split("|") else if(line.contains("----")) line.split("----") else listOf(line);val email=p.firstOrNull()?.trim()?.lowercase().orEmpty();if(!android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()){invalid++;return@forEach};var pass="";var rt="";var cid="";if(line.contains("|")){pass=p.getOrNull(1).orEmpty().trim();val uuid=Regex("(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");val last=p.lastIndex;val uuidAtEnd=last>=3&&uuid.matches(p[last].trim());if(uuidAtEnd){cid=p[last].trim();rt=p.subList(2,last).joinToString("|").trim()}else{val idx=p.indexOfFirst{uuid.matches(it.trim())};if(idx>=2){cid=p[idx].trim();rt=p.subList(2,idx).joinToString("|").trim()}else if(p.size>=4){rt=p.subList(2,p.lastIndex).joinToString("|").trim();cid=p.last().trim()}else if(p.size==3)rt=p[2].trim()}} else if(line.contains("----")){pass=p.getOrNull(1).orEmpty().trim();rt=p.getOrNull(2).orEmpty().trim();cid=p.getOrNull(3).orEmpty().trim()};val old=map[email];if(old==null||rt.isNotBlank()&&old.refreshToken.isBlank())map[email]=MailAccount(email,pass,rt,cid) }
        val before=store.accounts().size;map.values.forEach{store.put(it)};refreshAccounts();status.text="اكتمل استيراد $name\nعناوين صحيحة: ${map.size} — غير صالحة: $invalid — جديدة: ${store.accounts().size-before}"
    }catch(e:Exception){status.text="تعذر استيراد الملف: ${e.message}"} }
}
