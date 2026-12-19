package com.damianq1.multisourcepl

import com.damianq1.multisourcepl.providers.ObejrzyjToProvider
import com.damianq1.multisourcepl.providers.SerialeVipProvider

object MultiSourcePlPlugin {
    val serialeVip = SerialeVipProvider()
    val obejrzyjTo = ObejrzyjToProvider()
}
