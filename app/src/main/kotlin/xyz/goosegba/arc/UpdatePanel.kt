// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import xyz.goosegba.arc.UpdateStage.*

/** Native screen shared by both channels. The channel controller owns all actions and I/O. */
internal class UpdatePanel(
    context: Context, private val logo: Drawable, private val identity: PackageIdentity,
    private val play: Boolean, private val history: Boolean, private val reduced: Boolean,
    private val back: () -> Unit, private val action: (UpdateAction) -> Unit,
    private val options: (UpdateOptions) -> Unit,
    private val storeOnly: Boolean = false,
) : ScrollView(context) {
    private val zh=resources.configuration.locales[0].language=="zh"
    private val paper=0xff101419.toInt()
    private val ink=0xfff3f4f6.toInt()
    private val sub=0xffb0bac6.toInt()
    private val orange=0xffffa749.toInt()
    private val panel=0xe6202730.toInt()
    private val line=0xff313a46.toInt()
    private fun t(c:String,e:String)=if(zh)c else e
    private fun dp(value:Int)=(value*resources.displayMetrics.density+0.5f).toInt()
    private fun rounded(color:Int,r:Int)=GradientDrawable().apply {
        setColor(color)
        cornerRadius=dp(r).toFloat()
    }
    private fun column()=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
    private val root=column()
    private var previous: UpdateState?=null
    private var detailed=false
    private var fingerprint=false
    private var expanded=false
    private var bar:ProgressBar?=null
    private var rate:TextView?=null
    private var percent:TextView?=null

    init {
        setBackgroundColor(paper)
        root.setPadding(dp(20),dp(8),dp(20),dp(32))
        addView(root, LayoutParams(-1,-2))
    }

    private fun <T:View> LinearLayout.row(v:T,margin:Int=0,h:Int=-2):T {
        addView(v,LinearLayout.LayoutParams(-1,h).apply { topMargin=dp(margin) })
        return v
    }
    private fun LinearLayout.label(s:String,size:Int=15,color:Int=ink,bold:Boolean=false,
                                   margin:Int=0,center:Boolean=false):TextView {
        return row(TextView(context).apply {
            text=s
            textSize=size.toFloat()
            setTextColor(color)
            if(bold) setTypeface(Typeface.DEFAULT,Typeface.BOLD)
            if(center) gravity=Gravity.CENTER
            setLineSpacing(dp(2).toFloat(),1f)
        },margin)
    }
    private fun LinearLayout.card() = row(column().apply {
        background=rounded(panel,22)
        setPadding(dp(18),dp(16),dp(18),dp(16))
    },16)

    private fun LinearLayout.button(s:String, primary:Boolean=false, click:()->Unit) {
        label(s,16,if(primary)paper else ink,true,10,true).apply {
            background=android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x35ffffff),rounded(if(primary) orange else line,15),null)
            minHeight=dp(50)
            setPadding(dp(10),dp(10),dp(10),dp(10))
            setOnClickListener { click() }
        }
    }
    private fun LinearLayout.link(s:String,click:()->Unit) {
        label(s,15,orange,true,3,true).apply {
            minHeight=dp(46)
            setOnClickListener { click() }
        }
    }
    private fun LinearLayout.option(s:String,value:Boolean,set:(Boolean)->Unit) {
        row(Switch(context).apply {
            text=s
            setTextColor(ink)
            textSize=15f
            minHeight=dp(50)
            switchPadding=dp(14)
            isChecked=value
            setOnCheckedChangeListener { _,checked -> set(checked) }
        })
    }
    private fun size(bytes:Long)=String.format(Locale.US,"%.2f MiB",bytes/1048576.0)
    private fun date(r:ReleaseInfo)=DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(r.published*1000))
    private fun name(r:ReleaseInfo)=r.name.ifBlank { t("版本号 ","Build ") + r.code }
    private fun layoutKey(s:UpdateState)=s.copy(done=0,rate=0)
    fun render(s:UpdateState) {
        val old=previous
        previous=s
        if(old==null || layoutKey(s)!=layoutKey(old)) drawPage(s)
        updateRate(s)
    }

    private fun updateRate(s:UpdateState) {
        val total=s.latest?.size ?: return
        val value=if(total>0L) ((s.done*1000/total).coerceIn(0,1000)).toInt() else 0
        bar?.progress=value
        percent?.text=size(s.done)+"  /  "+size(total)+"     "+(value/10)+"%"
        rate?.text=if(s.rate<=0) "" else size(s.rate)+"/s     "+t("预计剩余 ","About ")+
            (s.remainingSeconds?.toString() ?: "0")+t(" 秒"," s left")
    }

    private fun title(step:UpdateStage)=when(step) {
        IDLE -> t("检查可用更新","Check for updates")
        CHECKING -> t("正在检查…","Checking…")
        CURRENT -> t("已是最新版本","You're up to date")
        AVAILABLE -> t("发现新版本","An update is available")
        PAUSED -> t("已暂停下载","Paused")
        TRANSFER -> t("正在下载更新","Downloading update")
        CANCELLED -> t("已取消下载","Download cancelled")
        CHECKSUM -> t("正在核对安装包和签名","Verifying package and signature")
        READY -> if(play)t("更新已就绪","Ready to restart") else t("准备安装","Ready to install")
        WAITING -> t("等待网络或后台调度","Waiting for network or scheduler")
        INSTALLING -> t("等待系统安装","Waiting for installation")
        STORE -> t("通过 Google Play 更新","Update via Google Play")
        DENIED -> t("暂时无法取得下载授权","Download authorization unavailable")
        APPROVAL -> t("需确认本机更新权限","Approve updates on this device")
        INVALID -> t("更新未通过校验","Update verification failed")
        RETRY -> t("更新暂时中断","Update interrupted")
        UNAVAILABLE -> t("暂时没有可用的更新信息","No update information available")
    }

    private fun drawPage(s:UpdateState) {
        root.removeAllViews()
        bar=null
        percent=null
        rate=null
        root.apply {
            label("‹   "+if(history)t("更新日志","Release history") else t("软件更新","Software update"),
                19,ink,true).apply {
                minHeight=dp(48)
                gravity=Gravity.CENTER_VERTICAL
                contentDescription=t("返回","Go back")
                setOnClickListener { back() }
            }
            if(history) {
                if(s.history.isEmpty()) label(if(s.offlineHistory)t("当前仅能查看随附日志","Only bundled notes are available")
                    else t("尚无在线记录","No online releases to show"),15,sub,margin=18)
                s.history.forEach { r ->
                    card().apply {
                        label("GooseyArc  "+name(r),19,ink,true)
                        label(date(r)+"   ·   "+size(r.size),13,sub,margin=5)
                        label(r.notes(zh),15,ink,margin=12)
                    }
                }
                button(t("查看随附更新日志","View bundled changelog")) { action(UpdateAction.HISTORY) }
                return
            }
            addView(ImageView(context).apply { setImageDrawable(logo) },
                LinearLayout.LayoutParams(dp(78),dp(78)).apply { gravity=Gravity.CENTER_HORIZONTAL; topMargin=dp(14) })
            label("GooseyArc",25,ink,true,10,true)
            label(t("当前版本 ","Installed ")+identity.name+"  ·  "+if(play)"Google Play" else t("官网版","Website"),
                14,sub,false,2,true)
            val release=s.latest
            card().apply {
                label(title(s.stage), if(release==null) 19 else 15,orange,true)
                if (release!=null && release.code>identity.code && s.stage !in listOf(UNAVAILABLE,INVALID)) {
                    label("GooseyArc  "+name(release),23,ink,true,5)
                    val meta=listOfNotNull(if(release.published>0) date(release) else null,
                        if(release.size>0)size(release.size) else null)
                    if(meta.isNotEmpty()) label(meta.joinToString("   ·   "),14,sub,margin=4)
                    if(s.stage in listOf(TRANSFER,PAUSED,WAITING) && release.size>0) {
                        bar=row(ProgressBar(context,null,android.R.attr.progressBarStyleHorizontal).apply {
                            max=1000
                            progressTintList=android.content.res.ColorStateList.valueOf(orange)
                        },13,dp(9))
                        percent=label("",14,ink,margin=7)
                        if(s.stage==TRANSFER) rate=label("",13,sub,margin=3)
                    }
                    val text=release.notes(zh)
                    if(text.isNotBlank()) {
                        label(t("本次更新","What's new"),16,ink,true,17)
                        label(text,15,sub,margin=6).apply {
                            maxLines=if(expanded)Int.MAX_VALUE else 4
                            ellipsize=TextUtils.TruncateAt.END
                            post {
                                if(parent!=null && (expanded || (lineCount>0 && (layout?.getEllipsisCount(lineCount-1)?:0) > 0))) {
                                    (parent as? LinearLayout)?.link(if(expanded)t("收起","Show less") else t("展开完整日志","Read all changes")) {
                                        expanded=!expanded
                                        drawPage(s)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            when(s.stage) {
                AVAILABLE, PAUSED, CANCELLED -> {
                    button(if(s.stage==PAUSED)t("继续下载","Resume") else t("立即更新","Update now"),true) { action(UpdateAction.DOWNLOAD) }
                    if(s.stage==PAUSED) link(t("取消下载","Cancel download")) { action(UpdateAction.CANCEL) }
                    else if(!s.later) link(t("稍后提醒我","Remind me later")) { action(UpdateAction.LATER); back() }
                }
                READY -> {
                    if(!play) label(t("安装前会再次核验签名与下载权限。若系统要求允许安装，请返回后再次点击安装。",
                        "The signature and purchase will be checked again. After granting installation access, return and tap Install again."),14,sub,margin=12)
                    button(if(play)t("重启并安装","Restart and install") else t("安装更新","Install update"),true) { action(UpdateAction.INSTALL) }
                    if(!play) link(t("移除安装包","Remove installer")) { action(UpdateAction.CANCEL) }
                }
                WAITING, TRANSFER -> if(!play) {
                    button(t("暂停下载","Pause")) { action(UpdateAction.PAUSE) }
                    link(t("取消下载","Cancel download")) { action(UpdateAction.CANCEL) }
                }
                APPROVAL -> {
                    label(t("请在官网核对设备与密钥编号，确认后回到这里继续下载。","Match these device and key references on the website, then return to continue."),15,sub,margin=12)
                    if(s.binding.isNotEmpty()) label(s.binding,18,ink,true,8,true)
                    button(t("前往我的订单确认","Approve in My orders"),true) { action(UpdateAction.VERIFY) }
                    button(t("已确认，继续下载","Approved · Continue")) { action(UpdateAction.DOWNLOAD) }
                }
                DENIED -> {
                    label(t("请核对安装来源、系统时间、设备绑定及购买状态。","Check the installed build, system clock, device registration and purchase status."),14,sub,margin=10)
                }
                INVALID -> label(t("已阻止安装。请重新检查更新。","Installation blocked. Check for an update again."),15,sub,margin=12)
                RETRY -> if(!play && release!=null && release.code>identity.code) {
                    button(t("重试下载","Retry download"),true) { action(UpdateAction.DOWNLOAD) }
                    link(t("取消下载","Cancel download")) { action(UpdateAction.CANCEL) }
                }
                else -> Unit
            }
            if(!s.active && s.stage!=CHECKING) {
                if(play) button(t("在 Google Play 中查看","Open Google Play"),s.stage==STORE) { action(UpdateAction.STORE) }
                if(!play && s.stage in listOf(UNAVAILABLE,RETRY,DENIED,INVALID,APPROVAL))
                    button(t("官网订单与下载","Website orders and downloads")) { action(UpdateAction.ORDERS) }
                if(!storeOnly) button(t("检查更新","Check for updates"),s.stage in listOf(IDLE,INVALID,CURRENT,UNAVAILABLE)) { action(UpdateAction.CHECK) }
            }
            link(t("历史更新日志","Release history")) { action(UpdateAction.HISTORY) }
            card().apply {
                label(t("安装来源核验","Verify installation"),16,ink,true)
                label(if(identity.official)t("包名与官方 G2 签名证书一致","Package and official G2 certificate match")
                    else t("未能匹配官方发行身份","Official release identity not matched"),14,sub,margin=5)
                if(fingerprint) {
                    label(identity.id+"  ·  "+identity.code,13,sub,margin=6)
                    label(t("本机证书 SHA-256","Installed certificate SHA-256")+"\n"+(identity.signer ?: "—"),13,ink,margin=7).setTextIsSelectable(true)
                    label(t("官方证书 SHA-256","Official certificate SHA-256")+"\n"+G2_SHA256,13,sub,margin=7).setTextIsSelectable(true)
                    if(release?.sha256?.isNotEmpty()==true) label(t("更新包 SHA-256","Update SHA-256")+"\n"+release.sha256,13,sub,margin=7).setTextIsSelectable(true)
                }
                link(if(fingerprint)t("收起","Hide details") else t("查看证书与摘要","Show certificate and digest")) {
                    fingerprint=!fingerprint
                    drawPage(previous ?: s)
                }
            }
            card().apply {
                label(t("更新偏好","Preferences"),16,ink,true)
                val o=s.options
                if(!storeOnly) option(t("自动检查更新","Check daily"),o.daily) { options(o.copy(daily=it)) }
                if(!play) {
                    option(t("仅通过 Wi-Fi 自动下载","Auto-download on Wi-Fi only"),o.wifiOnly) { options(o.copy(wifiOnly=it)) }
                    option(t("自动下载更新","Download automatically"),o.download) { options(o.copy(download=it)) }
                } else if(storeOnly) label(t("此版本由 Google Play 管理检查、下载和提醒。","Google Play manages checks, downloads and notifications for this build."),14,sub,margin=8)
                else label(t("自动下载由 Google Play 管理。","Google Play manages automatic downloads."),14,sub)
                if(!storeOnly) option(t("新版本提醒","Update reminders"),o.remind) { options(o.copy(remind=it)) }
            }
        }
        updateRate(s)
        if(!reduced && isAttachedToWindow && s.stage!=TRANSFER) {
            root.alpha=0.82f
            root.animate().alpha(1f).setDuration(150).start()
        }
    }
}
