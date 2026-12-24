package com.utaraintellegence.tara.wakeword

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

internal const val WAKE_WORD_SAMPLE_RATE = 16_000
internal const val WAKE_WORD_TOKENS = "▁HE Y ▁TA RA"

private const val MODEL_DIRECTORY = "kws/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"

internal fun createWakeWordSpotterConfig() = KeywordSpotterConfig(
    featConfig = FeatureConfig(sampleRate = WAKE_WORD_SAMPLE_RATE, featureDim = 80),
    modelConfig = OnlineModelConfig(
        transducer = OnlineTransducerModelConfig(
            encoder = "$MODEL_DIRECTORY/encoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            decoder = "$MODEL_DIRECTORY/decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            joiner = "$MODEL_DIRECTORY/joiner-epoch-12-avg-2-chunk-16-left-64.onnx",
        ),
        tokens = "$MODEL_DIRECTORY/tokens.txt",
        modelType = "zipformer2",
    ),
    keywordsFile = "$MODEL_DIRECTORY/keywords.txt",
)
