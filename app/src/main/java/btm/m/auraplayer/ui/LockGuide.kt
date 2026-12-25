// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

/** Paths vary between regions. Private OEM switches cannot be verified from Android's public APIs. */
internal data class LockGuide(val permission:String,val battery:String,val card:String) {
    companion object {
        fun forPhone(brand:FloatingLyricsBrand):LockGuide=when(brand) {
            FloatingLyricsBrand.VIVO -> LockGuide(
                "设置或 i 管家 → 权限管理 → 听川。查看「后台弹出界面」「锁屏显示」等可用开关。若系统提示悬浮窗受限，请先核对应用来源。",
                "设置 → 电池 → 后台耗电管理 → 听川。仅在熄屏后播放会中断时，检查是否允许后台运行、自启动。",
                "通知与状态栏 → 应用通知 → 听川，检查锁屏通知和「锁屏播放器入口」类别。原子随身听由系统管理。")
            FloatingLyricsBrand.XIAOMI -> LockGuide(
                "应用信息 → 权限管理或其他权限 → 允许后台弹出界面、锁屏显示。系统可能默认限制后台弹出。",
                "应用信息 → 省电策略。播放会中断时，检查是否限制后台运行和自启动。",
                "通知与状态栏 → 锁屏通知，找到听川和对应通知类别。")
            FloatingLyricsBrand.OPPO_GROUP -> LockGuide(
                "应用管理 → 听川 → 权限。核对悬浮窗和可用的「后台弹出界面」。OxygenOS 可在特殊应用权限中查找「显示在其他应用上层」。",
                "应用信息 → 耗电管理／电池用量 → 允许后台活动。ColorOS 和真我可另查设置 → 应用 → 自启动。一加请查看应用电池管理。",
                "通知与状态栏 → 应用通知 → 听川，选择锁屏显示。")
            FloatingLyricsBrand.HONOR -> LockGuide(
                "设置 → 应用 → 权限管理 → 听川，核对悬浮窗及系统提供的后台弹出选项。",
                "应用 → 应用启动管理 → 听川。后台中断时检查手动管理中的允许后台活动，需要时再核对自启动。",
                "通知和状态栏 → 听川，检查允许通知及各类别的锁屏通知。")
            FloatingLyricsBrand.HUAWEI -> LockGuide(
                "在支持 Android 应用安装的设备上，前往应用管理 → 听川 → 权限查看悬浮窗。兼容环境可能限制后台启动。",
                "在设置中搜索应用启动管理，核对听川的允许后台活动。若播放仍中断，可检查电池优化。",
                "通知和状态栏 → 听川，检查各通知类别的锁屏通知和静默通知策略。")
            FloatingLyricsBrand.SAMSUNG -> LockGuide(
                "设置 → 应用程序 → 听川 → 出现在其他应用顶部。系统仍可限制后台弹出。",
                "电池 → 后台使用限制。若播放中断，检查休眠和深度休眠应用列表。",
                "通知 → 锁屏通知。支持 Now bar 的机型可在锁定屏幕和息屏提醒中查看媒体控制。")
            FloatingLyricsBrand.MEIZU -> LockGuide(
                "在手机管家或应用信息中检查听川的悬浮窗，其他权限请以当前 Flyme 菜单为准。",
                "若播放中断，在电池或手机管家中检查应用后台运行限制。",
                "在通知管理中检查听川的锁屏通知和类别。")
            FloatingLyricsBrand.GENERIC_ANDROID -> LockGuide(
                "设置 → 应用 → 特殊应用权限 → 显示在其他应用上层。系统可能限制后台弹出，可点按媒体卡片。",
                "仅当播放中断时检查应用信息中的电池使用和后台限制。",
                "设置 → 通知 → 锁屏上的通知，并检查听川的通知类别。")
        }
    }
}
