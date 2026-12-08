package com.inloe.poc.bid.score;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidScoreSheetTest {

    @Test
    void maxScorePrefersTrailingRange() {
        assertThat(BidScoreSheet.maxScore(Map.of(
                "title", "商务部分（60分） 经营状况",
                "body", "连续3年盈利得5分，两年盈利得3分，一年盈利得1分，三年亏损得0分。 0-5 5")))
                .isEqualTo(5.0);
    }

    @Test
    void maxScoreReadsFullMarkAndCap() {
        assertThat(BidScoreSheet.maxScore(Map.of(
                "body", "基准价为满分40分，价格得分=基准价÷投标报价×满分分值40分。")))
                .isEqualTo(40.0);
        assertThat(BidScoreSheet.maxScore(Map.of(
                "body", "每提供一个证书得1分，最多得4分，不提供不得分。 0-4 4")))
                .isEqualTo(4.0);
    }

    @Test
    void maxScoreNullForRankingRuleParagraph() {
        assertThat(BidScoreSheet.maxScore(Map.of(
                "title", "技术条款评分（40分）",
                "body", "综合评定从低到高排序，分数按排名依次增加一个梯度。")))
                .isNull();
    }

    @Test
    void rankingItemsAreNotAutoScored() {
        List<Map<String, Object>> rows = BidScoreSheet.sheet(
                List.of(Map.of("clauseId", "c1", "title", "CPU性能",
                        "body", "对CPU总体算力排序，从低到高依次给0-5分。 0-5 5")),
                List.of(), Map.of(), "某公司");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("maxScore")).isEqualTo(5.0);
        assertThat((String) rows.get(0).get("suggestion")).contains("需横向比较");
    }

    @Test
    void itemsWithoutMaxScorePointBackToRecategorize() {
        List<Map<String, Object>> rows = BidScoreSheet.sheet(
                List.of(Map.of("clauseId", "c2", "title", "评标委员会成员不得收受财物",
                        "body", "评标委员会成员不得收受他人的财物或者其他好处。")),
                List.of(), Map.of(), "某公司");
        assertThat(rows.get(0).get("maxScore")).isNull();
        assertThat((String) rows.get(0).get("suggestion")).contains("未识别分值");
    }
}
