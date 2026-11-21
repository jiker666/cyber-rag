package com.cyberrag.dto.wiki;

import lombok.Data;

/** 人工编辑 Wiki 页面请求。 */
@Data
public class WikiPageUpdateRequest {
    private String title;
    private String summary;
    private String contentMd;
    private String changeSummary;
}
