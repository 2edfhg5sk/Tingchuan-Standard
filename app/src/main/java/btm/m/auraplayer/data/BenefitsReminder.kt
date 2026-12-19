package btm.m.auraplayer.data

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.WorkManager

/** Retire 1.0.3 external reminders on upgrade. No new jobs are scheduled. */
class BenefitsReminder(ctx:Context, params:WorkerParameters) : Worker(ctx,params) {
    override fun doWork():Result {
        applicationContext.getSharedPreferences("fusion.tools",0).edit().remove("remind").apply()
        WorkManager.getInstance(applicationContext).cancelUniqueWork("fusion.daily.benefits")
        return Result.success()
    }
}
