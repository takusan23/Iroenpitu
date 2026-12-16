package io.github.takusan23.iroenpitu

import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** S3 クライアント */
@OptIn(ExperimentalTime::class)
object AwsS3Client {

    // Kotlin Multiplatform HTTP Client
    private val httpClient = HttpClient()

    // xml パーサーの代わりに正規表現
    private val REGEX_KEY = "<Key>(.*?)</Key>".toRegex()
    private val REGEX_LAST_MODIFIED = "<LastModified>(.*?)</LastModified>".toRegex()
    private val REGEX_IS_TRUNCATED = "<IsTruncated>(.*?)</IsTruncated>".toRegex()
    private val REGEX_NEXT_CONTINUATION_TOKEN = "<NextContinuationToken>(.*?)</NextContinuationToken>".toRegex()

    /**
     * バケット内のオブジェクト一覧を取得する
     *
     * @param bucketName バケット名
     */
    suspend fun getObjectList(bucketName: String): List<ListObject> {
        // すべて取得するため
        val allContentsList = mutableListOf<ListObject>()
        var nextContinuationToken: String? = null
        while (true) {
            val listObjectsV2Result = getListObjectsV2(bucketName, nextContinuationToken) ?: break
            allContentsList += listObjectsV2Result.contents
            nextContinuationToken = listObjectsV2Result.nextContinuationToken
            if (!listObjectsV2Result.isTruncated) {
                break
            }
        }
        // 日付ソート
        return allContentsList.sortedByDescending { it.lastModified }
    }

    /**
     * S3 バケットにデータを投稿する
     *
     * @param bucketName バケット名
     * @param key オブジェクトのキー（名前）
     * @param byteArray バイナリデータ
     */
    @OptIn(ExperimentalStdlibApi::class)
    suspend fun putObject(
        bucketName: String,
        key: String,
        byteArray: ByteArray
    ): Boolean {
        // 認証情報を読み出す
        val (region, accessKey, secretAccessKey) = loadAwsCredential() ?: return false

        val now = Clock.System.now()
        val url = "https://s3.$region.amazonaws.com/$bucketName/$key"
        val amzDateString = now.formatAmzDateString()
        val yyyyMMddString = now.formatYearMonthDayDateString()

        // 署名を作成
        val requestHeader = hashMapOf(
            "x-amz-date" to amzDateString,
            "host" to "s3.$region.amazonaws.com"
        )
        val signature = generateAwsSign(
            encodedUrl = url,
            httpMethod = "PUT",
            contentType = null,
            region = region,
            service = "s3",
            amzDateString = amzDateString,
            yyyyMMddString = yyyyMMddString,
            secretAccessKey = secretAccessKey,
            accessKey = accessKey,
            requestHeader = requestHeader,
            payloadSha256 = byteArray.sha256().toHexString()
        )

        // PutObject する
        val response = httpClient.put {
            url(url)
            headers {
                requestHeader.forEach { (name, value) ->
                    this[name] = value
                }
                this["Authorization"] = signature
            }
            setBody(byteArray)
        }
        return response.status == HttpStatusCode.OK
    }

    /**
     * オブジェクトを削除する
     *
     * @param bucketName バケット名
     * @param key オブジェクトのキー
     */
    suspend fun deleteObject(
        bucketName: String,
        key: String
    ): Boolean {
        // 認証情報を読み出す
        val (region, accessKey, secretAccessKey) = loadAwsCredential() ?: return false

        val now = Clock.System.now()
        val url = "https://s3.$region.amazonaws.com/$bucketName/$key"
        val amzDateString = now.formatAmzDateString()
        val yyyyMMddString = now.formatYearMonthDayDateString()

        // 署名を作成
        val requestHeader = hashMapOf(
            "x-amz-date" to amzDateString,
            "host" to "s3.$region.amazonaws.com"
        )
        val signature = generateAwsSign(
            encodedUrl = url,
            httpMethod = "DELETE",
            contentType = null,
            region = region,
            service = "s3",
            amzDateString = amzDateString,
            yyyyMMddString = yyyyMMddString,
            secretAccessKey = secretAccessKey,
            accessKey = accessKey,
            requestHeader = requestHeader
        )

        // 削除する
        val response = httpClient.delete {
            url(url)
            headers {
                // 署名をリクエストヘッダーにつける
                requestHeader.forEach { (name, value) ->
                    this[name] = value
                }
                this["Authorization"] = signature
            }
        }
        // 204 No Content を返す
        return response.status == HttpStatusCode.NoContent
    }

    /**
     * S3 バケット内のオブジェクト一覧を取得する
     *
     * @param bucketName バケット名
     * @param continuationToken 続きのトークン
     * @return オブジェクト一覧
     */
    private suspend fun getListObjectsV2(
        bucketName: String,
        continuationToken: String? = null
    ): ListObjectsV2Result? {
        // 認証情報を読み出す
        val (region, accessKey, secretAccessKey) = loadAwsCredential() ?: return null

        val now = Clock.System.now()
        val url = if (continuationToken != null) {
            // 多分 URL エンコードが必要
            "https://s3.$region.amazonaws.com/${bucketName}/?list-type=2&continuation-token=${continuationToken.encodeURLParameter()}"
        } else {
            "https://s3.$region.amazonaws.com/${bucketName}/?list-type=2"
        }
        val amzDateString = now.formatAmzDateString()
        val yyyyMMddString = now.formatYearMonthDayDateString()

        // 署名を作成
        val requestHeader = hashMapOf(
            "x-amz-date" to amzDateString,
            "host" to "s3.$region.amazonaws.com"
        )
        val signature = generateAwsSign(
            encodedUrl = url,
            httpMethod = "GET",
            contentType = null,
            region = region,
            service = "s3",
            amzDateString = amzDateString,
            yyyyMMddString = yyyyMMddString,
            secretAccessKey = secretAccessKey,
            accessKey = accessKey,
            requestHeader = requestHeader
        )

        // レスポンス xml を取得
        val response = httpClient.get {
            url(url)
            headers {
                // 署名をリクエストヘッダーにつける
                requestHeader.forEach { (name, value) ->
                    this[name] = value
                }
                this["Authorization"] = signature
            }
        }

        // XML パーサー入れるまでもないので、正規表現で戦う、、、
        val responseXml = response.bodyAsText()
        // XML の上の方にある
        val isTruncated = REGEX_IS_TRUNCATED.find(responseXml)?.groupValues?.get(1) == "true"
        val nextContinuationToken = REGEX_NEXT_CONTINUATION_TOKEN.find(responseXml)?.groupValues?.get(1)

        // 画像の分だけある
        val keyList = REGEX_KEY.findAll(responseXml).toList().map { it.groupValues[1] }
        val lastModifiedList = REGEX_LAST_MODIFIED.findAll(responseXml).toList().map { it.groupValues[1] }
        val contents = keyList.indices.map { index ->
            ListObject(
                key = keyList[index],
                lastModified = lastModifiedList[index]
            )
        }

        return ListObjectsV2Result(isTruncated, nextContinuationToken, contents)
    }

    /**
     * [preference]から AWS の認証情報を得る。
     * @return リージョン、アクセスキー、シークレットアクセスキー。ない場合は null
     */
    private suspend fun loadAwsCredential(): Triple<String, String, String>? {
        val map = preference.load()
        return Triple(
            first = map[Preference.KEY_REGION] ?: return null,
            second = map[Preference.KEY_ACCESS_KEY] ?: return null,
            third = map[Preference.KEY_SECRET_ACCESS_LEY] ?: return null
        )
    }

    data class ListObject(
        val key: String,
        val lastModified: String
    )

    private data class ListObjectsV2Result(
        val isTruncated: Boolean,
        val nextContinuationToken: String?,
        val contents: List<ListObject>
    )
}
