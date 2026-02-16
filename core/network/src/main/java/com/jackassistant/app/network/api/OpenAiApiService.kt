package com.jackassistant.app.network.api

import com.jackassistant.app.network.TranscriptionResponse
import com.jackassistant.app.network.TtsRequest
import okhttp3.MultipartBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part

interface OpenAiApiService {
    @Multipart
    @POST("v1/audio/transcriptions")
    suspend fun transcribeAudio(
        @Header("Authorization") authorization: String,
        @Part file: MultipartBody.Part,
        @Part("model") model: okhttp3.RequestBody
    ): Response<TranscriptionResponse>

    @POST("v1/audio/speech")
    suspend fun generateSpeech(
        @Header("Authorization") authorization: String,
        @Header("Content-Type") contentType: String = "application/json",
        @Body request: TtsRequest
    ): Response<ResponseBody>
}
