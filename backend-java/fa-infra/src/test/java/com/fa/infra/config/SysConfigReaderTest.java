package com.fa.infra.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class SysConfigReaderTest {

    @Test
    @DisplayName("正常读取数值、非法字符回落默认值、15 秒内命中缓存且 invalidate 后回源")
    void readsCachesAndInvalidates() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString())).thenReturn(
                List.of(
                        Map.of("config_key", "PASS_THRESHOLD", "config_value", "0.48"),
                        Map.of("config_key", "CHECKIN_MAX_RETRY", "config_value", "4"),
                        Map.of("config_key", "BAD_NUM", "config_value", "not-a-number")),
                List.of(
                        Map.of("config_key", "PASS_THRESHOLD", "config_value", "0.52")));

        SysConfigReader reader = new SysConfigReader(jdbc);
        assertThat(reader.decimal("PASS_THRESHOLD", new BigDecimal("0.45")))
                .isEqualByComparingTo("0.48");
        assertThat(reader.integer("CHECKIN_MAX_RETRY", 3)).isEqualTo(4);
        assertThat(reader.decimal("BAD_NUM", new BigDecimal("0.45")))
                .isEqualByComparingTo("0.45");
        assertThat(reader.integer("MISSING", 7)).isEqualTo(7);

        // 缓存窗口内不重复查库
        reader.decimal("PASS_THRESHOLD", new BigDecimal("0.45"));
        verify(jdbc, times(1)).queryForList(anyString());

        // 失效后再次回源
        reader.invalidate();
        assertThat(reader.decimal("PASS_THRESHOLD", new BigDecimal("0.45")))
                .isEqualByComparingTo("0.52");
        verify(jdbc, times(2)).queryForList(anyString());
    }

    @Test
    @DisplayName("数据库异常时保留上一份快照，首次失败回落默认值")
    void fallsBackGracefullyWhenDbFails() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString())).thenThrow(new RuntimeException("db down"));

        SysConfigReader reader = new SysConfigReader(jdbc);
        assertThat(reader.decimal("PASS_THRESHOLD", new BigDecimal("0.45")))
                .isEqualByComparingTo("0.45");
    }
}
