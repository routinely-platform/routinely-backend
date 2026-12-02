package com.routinely.web.query;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.routinely.web.handler.GlobalExceptionHandler;
import jakarta.validation.Valid;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(controllers = QueryBindersTest.TestController.class)
@Import({GlobalExceptionHandler.class, QueryBindersTest.TestController.class})
@DisplayName("쿼리 DTO 바인더 제한")
class QueryBindersTest {

    @SpringBootConfiguration
    static class TestConfig {
    }

    @Getter
    @Setter
    public static class ProbeQuery {
        static final String[] FIELDS = {"page", "categoryCode"};

        @IntParam(message = "page는 숫자여야 합니다.", min = 0, minMessage = "page는 0 이상이어야 합니다.",
                blankMessage = "page는 필수입니다.")
        private String page = "0";
        private List<String> categoryCode;

        public void setPage(String page) {
            this.page = QueryValues.normalize(page, "0");
        }
    }

    @RestController
    static class TestController {

        @InitBinder("probeQuery")
        void bindProbeQuery(WebDataBinder binder) {
            QueryBinders.restrict(binder, ProbeQuery.FIELDS);
        }

        @GetMapping("/probe")
        String probe(@Valid @ModelAttribute("probeQuery") ProbeQuery query) {
            return "page=" + query.getPage() + "|categoryCode=" + query.getCategoryCode();
        }

        @GetMapping("/plain")
        String plain(@RequestParam(name = "page", required = false) Integer page) {
            return "page=" + page;
        }
    }

    @Autowired
    MockMvc mvc;

    @Test
    @DisplayName("헤더는 바인딩하지 않는다")
    void header_ignored() throws Exception {
        mvc.perform(get("/probe").header("Page", "5").header("categoryCode", "X"))
                .andExpect(content().string("page=0|categoryCode=null"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"!page", "_page", "!categoryCode", "_categoryCode", "categoryCode[0]", "categoryCode[256]", "unknown"})
    @DisplayName("기본값 · 마커 접두사, 인덱스 형식, 허용 밖 이름은 무시한다")
    void disallowedNames_ignored(String name) throws Exception {
        mvc.perform(get("/probe").param(name, "4"))
                .andExpect(status().isOk())
                .andExpect(content().string("page=0|categoryCode=null"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"categoryCode", "categoryCode[]"})
    @DisplayName("반복 파라미터와 [] 반복은 두 원소로 받는다")
    void repeated_bindsTwoElements(String name) throws Exception {
        mvc.perform(get("/probe").param(name, "A", "B"))
                .andExpect(content().string("page=0|categoryCode=[A, B]"));
    }

    @Test
    @DisplayName("빈 값은 기본값, 앞뒤 공백은 지운다")
    void emptyAndPadded_normalized() throws Exception {
        mvc.perform(get("/probe").param("page", "")).andExpect(content().string("page=0|categoryCode=null"));
        mvc.perform(get("/probe").param("page", " 2 ")).andExpect(content().string("page=2|categoryCode=null"));
    }

    @Test
    @DisplayName("검증 실패는 data.{파라미터명}에 문구 하나로 담긴다")
    void invalid_reportedByParameterName() throws Exception {
        mvc.perform(get("/probe").param("page", " "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("유효성 검사에 실패했습니다."))
                .andExpect(jsonPath("$.data.page").value("page는 필수입니다."));
        mvc.perform(get("/probe").param("page", "-1"))
                .andExpect(jsonPath("$.data.page").value("page는 0 이상이어야 합니다."));
        mvc.perform(get("/probe").param("page", "2147483648"))
                .andExpect(jsonPath("$.data.page").value("page는 숫자여야 합니다."));
    }

    @Test
    @DisplayName("제어문자만 있는 값(%00)은 값 없음이 아니라 형식 오류다 — trim으로 지워져도 원문을 둔다")
    void controlCharacterOnly_rejectedAsFormat() throws Exception {
        mvc.perform(get("/probe").param("page", "\u0000"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.page").value("page는 숫자여야 합니다."));
    }

    @Test
    @DisplayName("이름이 다른 @RequestParam 바인딩에는 제한이 걸리지 않는다")
    void otherBinding_unaffected() throws Exception {
        mvc.perform(get("/plain").param("page", "7")).andExpect(content().string("page=7"));
    }
}
