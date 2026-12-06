package com.tumuyan.ncnn.realsr

internal fun canShareTaskOutput(
    success: Boolean,
    benchmark: Boolean,
    directoryExport: Boolean,
    commandProducesImage: Boolean,
    inputIsGif: Boolean,
    outputFileExists: Boolean,
    outputGifExists: Boolean,
    savedOutputExists: Boolean,
): Boolean = success && !benchmark && !directoryExport && commandProducesImage &&
    (savedOutputExists || if (inputIsGif) outputGifExists else outputFileExists)
