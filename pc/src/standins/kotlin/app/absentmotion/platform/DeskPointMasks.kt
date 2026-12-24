package app.absentmotion.platform

import android.content.Context
import app.absentmotion.ai.PointMasks
import app.absentmotion.ai.SamPointMasks

internal suspend fun openPointMasks(context: Context): PointMasks? = SamPointMasks.open(context)
