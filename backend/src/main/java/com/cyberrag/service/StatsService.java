package com.cyberrag.service;

import java.util.List;
import java.util.Map;

/**
 * 后台统计服务。
 */
public interface StatsService {

    /** Dashboard 总览卡片 */
    Map<String, Object> overview();

    /** 最近 N 天问答趋势 */
    List<Map<String, Object>> qaTrend(int days);

    /** 热门问题类别(按知识库类别统计问答量) */
    List<Map<String, Object>> hotCategories(int limit);

    /** 知识库使用占比 */
    List<Map<String, Object>> kbUsage(int limit);

    /** 最近问答记录 */
    List<Map<String, Object>> recentQa(int limit);

    /** CYBERRAG X 总览扩展: Wiki/图谱/Agent/评测规模 + 服务健康 */
    Map<String, Object> xOverview();

    /** 平台活动流: 问答/编译/研究/评测混合时间线 */
    List<Map<String, Object>> activity(int limit);
}
