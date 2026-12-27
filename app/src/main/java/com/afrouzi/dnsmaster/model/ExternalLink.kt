package com.afrouzi.dnsmaster.model

import androidx.annotation.DrawableRes

class ExternalLink(
    @param:DrawableRes val icon: Int,
    val titleFa: String,
    val titleEn: String,
    val subtitle: String,
    val url: String
)
