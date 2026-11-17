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
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        store=MailStore(this)
        val activationPrefs=getSharedPreferences("local_activation", MODE_PRIVATE)
        if (activationPrefs.getBoolean("activated", false)) render() else renderActivation()
    }

    private fun renderActivation() {
        val page=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER
            setPadding(dp(28),dp(24),dp(28),dp(24))
            setBackgroundColor(0xFFF3F5FA.toInt())
        }
        val title=TextView(this).apply {
            text="✦  SuperLive Mail"
            textSize=27f
            gravity=Gravity.CENTER
            typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.BOLD)
            setTextColor(0xFF172554.toInt())
        }
        page.addView(title,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(12)})
        page.addView(TextView(this).apply {
            text="أدخل رمز التفعيل للمتابعة"
            textSize=16f
            gravity=Gravity.CENTER
            setTextColor(0xFF475467.toInt())
        },LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(24)})
        val code=EditText(this).apply {
            hint="رمز التفعيل"
            isSingleLine=true
            textSize=16f
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setPadding(dp(14),dp(14),dp(14),dp(14))
            background=rounded(0xFFFFFFFF.toInt(),14)
        }
        page.addView(code,LinearLayout.LayoutParams(-1,dp(54)).apply{bottomMargin=dp(14)})
        val activate=TextView(this).apply {
            text="تفعيل التطبيق"
            textSize=16f
            gravity=Gravity.CENTER
            typeface=android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFFFFF.toInt())
            background=rounded(0xFF315BE8.toInt(),14)
            isClickable=true
            isFocusable=true
            setPadding(dp(12),dp(16),dp(12),dp(16))
            setOnClickListener {
                if (code.text.toString() == "A@L@I@783005371") {
                    getSharedPreferences("local_activation", MODE_PRIVATE).edit().putBoolean("activated", true).apply()
                    Toast.makeText(this@MainActivity,"تم تفعيل التطبيق بنجاح",Toast.LENGTH_SHORT).show()
                    render()
                } else {
                    code.error="رمز التفعيل غير صحيح"
                    code.text.clear()
                }
            }
        }
        page.addView(activate,LinearLayout.LayoutParams(-1,dp(54)))
        setContentView(page)
    }

    private fun render() {
        root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(18),dp(22),dp(18),dp(28))
            setBackgroundColor(0xFFF3F5FA.toInt())
        }
        val scroll=ScrollView(this).apply { clipToPadding=false }
        scroll.addView(root)
        setContentView(scroll)

        val header=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER
            setPadding(dp(20),dp(26),dp(20),dp(24))
            background=rounded(0xFF172554.toInt(),24)
        }
        header.addView(TextView(this).apply {
            text="✦  SuperLive Mail"
            textSize=27f
            setTextColor(0xFFFFFFFF.toInt())
            gravity=Gravity.CENTER
            typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.BOLD)
        })
        header.addView(TextView(this).apply {
            text="إدارة حسابات Outlook ورموز التحقق بسهولة"
            textSize=13f
            gravity=Gravity.CENTER
            setTextColor(0xFFDCE6FF.toInt())
            setPadding(0,dp(8),0,0)
        })
        root.addView(header,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(16)})

        status=TextView(this).apply {
            text="●  جاهز"
            textSize=13f
            setTextColor(0xFF176B52.toInt())
            setPadding(dp(14),dp(13),dp(14),dp(13))
            background=rounded(0xFFE4F5EE.toInt(),14)
        }
        root.addView(status,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(16)})

        val actions=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(14),dp(14),dp(14),dp(8))
            background=rounded(0xFFFFFFFF.toInt(),20)
            elevation=dp(2).toFloat()
        }
        addButton(actions,"＋  إضافة حساب Outlook") { addAccountDialog() }
        addButton(actions,"▤  استيراد ملف TXT") {
            val i=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="text/plain";addCategory(Intent.CATEGORY_OPENABLE)}
            startActivityForResult(i,pickTxt)
        }
        addButton(actions,"⚙  الإعدادات") { settingsDialog() }
        root.addView(actions,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(22)})

        root.addView(TextView(this).apply {
            text="حساباتك"
            textSize=20f
            typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.BOLD)
            setTextColor(0xFF172554.toInt())
            setPadding(dp(2),0,0,dp(10))
        })
        accountList=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        root.addView(accountList)
        refreshAccounts()
        root.addView(TextView(this).apply {
            text="تعديل وبرمجة\nالمهندس علي المقطري\nالمهندس مهند الحمادي"
            textSize=17f
            typeface=android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.BOLD)
            gravity=Gravity.CENTER
            setTextColor(0xFF172554.toInt())
            setLineSpacing(dp(3).toFloat(),1.05f)
            setPadding(0,dp(26),0,dp(12))
        })
    }

    private fun rounded(color:Int,radius:Int):android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius=dp(radius).toFloat()
        }

    private fun addButton(parent:LinearLayout,label:String,action:()->Unit) {
        val primary=label.contains("إضافة")
        parent.addView(TextView(this).apply {
            text=label
            textSize=15f
            gravity=Gravity.CENTER
            typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
            setTextColor(if(primary) 0xFFFFFFFF.toInt() else 0xFF243B70.toInt())
            background=rounded(if(primary) 0xFF315BE8.toInt() else 0xFFEEF2FF.toInt(),14)
            isClickable=true
            isFocusable=true
            setOnClickListener{action()}
            setPadding(dp(12),dp(15),dp(12),dp(15))
        },LinearLayout.LayoutParams(-1,dp(52)).apply{bottomMargin=dp(8)})
    }

    private fun refreshAccounts() {
        accountList.removeAllViews()
        val list=store.accounts()
        if(list.isEmpty()) {
            accountList.addView(TextView(this).apply {
                text="لا توجد حسابات بعد\nأضف حساب Outlook أو استورد ملف TXT للبدء."
                textSize=14f
                gravity=Gravity.CENTER
                setPadding(dp(20),dp(28),dp(20),dp(28))
                setTextColor(0xFF667085.toInt())
                background=rounded(0xFFFFFFFF.toInt(),18)
            })
        }
        list.forEachIndexed { index,a ->
            val card=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                setPadding(dp(16),dp(16),dp(16),dp(14))
                background=rounded(0xFFFFFFFF.toInt(),20)
                elevation=dp(2).toFloat()
                contentDescription="الحساب رقم ${index+1}: ${a.email}"
            }
            val heading=LinearLayout(this).apply {
                orientation=LinearLayout.HORIZONTAL
                gravity=Gravity.CENTER_VERTICAL
            }
            heading.addView(TextView(this).apply {
                text="${index+1}"
                textSize=13f
                typeface=android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(0xFFFFFFFF.toInt())
                gravity=Gravity.CENTER
                background=rounded(0xFF315BE8.toInt(),12)
                setPadding(dp(11),dp(8),dp(11),dp(8))
            })
            val emailView=TextView(this).apply {
                text=a.email
                textSize=14f
                typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
                setTextColor(0xFF172554.toInt())
                setPadding(dp(12),dp(10),dp(4),dp(10))
                maxLines=2
                isClickable=true
                isFocusable=true
                contentDescription="اضغط لنسخ البريد الإلكتروني"
                setOnClickListener {
                    val cm=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Email",a.email))
                    Toast.makeText(this@MainActivity,"تم نسخ البريد الإلكتروني",Toast.LENGTH_SHORT).show()
                }
            }
            heading.addView(emailView,LinearLayout.LayoutParams(0,-2,1f))
            heading.addView(TextView(this).apply {
                text="نسخ"
                textSize=12f
                setTextColor(0xFF315BE8.toInt())
                setPadding(dp(8),dp(8),dp(4),dp(8))
                setOnClickListener { emailView.performClick() }
            })
            card.addView(heading)
            card.addView(TextView(this).apply {
                text="اضغط على البريد لنسخه"
                textSize=11f
                setTextColor(0xFF98A2B3.toInt())
                setPadding(dp(40),0,0,dp(10))
            })
            val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            fun actionButton(label:String,color:Int,weight:Float,action:()->Unit) {
                row.addView(TextView(this@MainActivity).apply {
                    text=label
                    textSize=12f
                    gravity=Gravity.CENTER
                    typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
                    setTextColor(color)
                    background=rounded(if(color==0xFFFFFFFF.toInt()) 0xFF315BE8.toInt() else 0xFFF0F3FA.toInt(),11)
                    isClickable=true
                    isFocusable=true
                    setPadding(dp(3),dp(12),dp(3),dp(12))
                    setOnClickListener{action()}
                },LinearLayout.LayoutParams(0,dp(44),weight).apply{marginEnd=dp(5)})
            }
            actionButton("جلب",0xFFFFFFFF.toInt(),1f){fetch(a)}
            actionButton("إعادة ربط",0xFF315BE8.toInt(),1.25f){relink(a)}
            actionButton("اختبار",0xFF315BE8.toInt(),0.9f){test(a)}
            actionButton("حذف",0xFFB42318.toInt(),0.75f){store.remove(a.email);refreshAccounts()}
            card.addView(row)
            accountList.addView(card,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(12)})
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
