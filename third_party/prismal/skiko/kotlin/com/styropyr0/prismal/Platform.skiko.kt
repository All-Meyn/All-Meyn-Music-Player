package com.styropyr0.prismal

internal val platformPipeline: PrismalGlassPipeline
    get() = PrismalGlassPipeline.Liquid

internal fun isPlatformSupported(): Boolean = true

internal fun canClipToPathOutline(): Boolean = true

internal fun needsGlassLayerRefresh(): Boolean = false
