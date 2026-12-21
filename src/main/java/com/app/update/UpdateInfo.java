package com.app.update;

/** Информация о доступном релизе на GitHub. */
public final class UpdateInfo {
    public final String version;
    public final String tag;
    public final String releaseUrl;
    public final String notes;
    public final String assetName;
    public final String assetUrl;
    public final long assetSize;
    public final String assetSha256;
    public final String platformLabel;

    public UpdateInfo(String version, String tag, String releaseUrl, String notes,
                      String assetName, String assetUrl, long assetSize,
                      String assetSha256, String platformLabel) {
        this.version = version;
        this.tag = tag;
        this.releaseUrl = releaseUrl;
        this.notes = notes == null ? "" : notes;
        this.assetName = assetName == null ? "" : assetName;
        this.assetUrl = assetUrl == null ? "" : assetUrl;
        this.assetSize = assetSize;
        this.assetSha256 = assetSha256 == null ? "" : assetSha256;
        this.platformLabel = platformLabel == null ? "" : platformLabel;
    }
}
