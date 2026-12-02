package com.routinely.web.query;

import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.servlet.support.ExtendedServletRequestDataBinder;

/**
 * 쿼리 DTO 바인더 제한(#225). 컨트롤러의 {@code @InitBinder("이름")}에서 부른다.
 *
 * <pre>{@code
 * @InitBinder("executionQuery")
 * void bindExecutionQuery(WebDataBinder binder) {
 *     QueryBinders.restrict(binder, ExecutionQuery.FIELDS);
 * }
 * }</pre>
 *
 * <p>Spring 기본 바인더는 {@code @RequestParam}보다 많은 입력을 읽는다. 여기서 끈다:
 * <ul>
 *   <li>허용 필드 밖의 이름 — 정확한 이름만 받는다. {@code categoryCode[]} 반복은 이름이 {@code categoryCode}로 바뀌어 통과하고,
 *       {@code categoryCode[0]} · {@code categoryCode[256]} 같은 인덱스 형식은 무시된다(제한이 없으면 {@code [256]}은 500)
 *   <li>필드 기본값 {@code !page} · 필드 마커 {@code _page} 접두사
 *   <li>요청 헤더 — {@code Page: 5} 헤더가 page에 들어가지 않게 한다
 * </ul>
 *
 * <p>{@code @InitBinder("이름")}의 이름은 컨트롤러 파라미터의 {@code @ModelAttribute("이름")}과 같아야 한다.
 * 이름을 빠뜨리면 다른 바인딩({@code @RequestParam} 변환 등)에도 걸리므로 반드시 지정한다.
 */
public final class QueryBinders {

    private QueryBinders() {
    }

    public static void restrict(WebDataBinder binder, String... allowedFields) {
        binder.setAllowedFields(allowedFields);
        binder.setFieldDefaultPrefix(null);
        binder.setFieldMarkerPrefix(null);
        // MVC가 실제로 만드는 바인더 타입이다(ServletRequestDataBinderFactory). 다른 타입은 헤더를 읽지 않는다
        if (binder instanceof ExtendedServletRequestDataBinder servletBinder) {
            servletBinder.addHeaderPredicate(name -> false);
        }
    }
}
