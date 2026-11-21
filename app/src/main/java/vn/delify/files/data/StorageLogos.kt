package vn.delify.files.data

import vn.delify.files.R

/** Brand logo resources used by the storage picker. Missing vendors fall back to a text tile. */
object StorageLogos {
    private val map: Map<String, Int> = mapOf(
        "telegram" to R.drawable.logo_telegram,
        "amazon_s3" to R.drawable.logo_amazon_s3,
        "cloudflare_r2" to R.drawable.logo_cloudflare_r2,
        "backblaze_b2" to R.drawable.logo_backblaze_b2,
        "wasabi" to R.drawable.logo_wasabi,
        "digitalocean_spaces" to R.drawable.logo_digitalocean_spaces,
        "minio" to R.drawable.logo_minio,
        "storj" to R.drawable.logo_storj,
        "scaleway" to R.drawable.logo_scaleway,
        "hetzner" to R.drawable.logo_hetzner,
        "idrive_e2" to R.drawable.logo_idrive_e2,
        "filebase" to R.drawable.logo_filebase,
        "oracle_object_storage" to R.drawable.logo_oracle_object_storage,
        "linode" to R.drawable.logo_linode,
        "dreamobjects" to R.drawable.logo_dreamobjects,
        "s3_custom" to R.drawable.logo_s3_custom,
        "nextcloud" to R.drawable.logo_nextcloud,
        "owncloud" to R.drawable.logo_owncloud,
        "seafile" to R.drawable.logo_seafile,
        "synology" to R.drawable.logo_synology,
        "qnap" to R.drawable.logo_qnap,
        "pcloud" to R.drawable.logo_pcloud,
        "koofr" to R.drawable.logo_koofr,
    )

    fun logoFor(presetId: String): Int? = map[presetId]
}
