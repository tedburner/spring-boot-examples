package com.simple.sample.handler;

import com.simple.sample.exception.BaseException;
import com.simple.sample.util.http.NewResponseModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * @author: kiturone
 * @date: 2019/8/15 10:43
 * @description: 全局异常捕获
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {


    @ExceptionHandler(value = BaseException.class)
    public Object baseErrorHandler(BaseException exception, HttpServletRequest request, HttpServletResponse response) {
        String url = request.getRequestURL().toString();
        log.error("请求：[{}],发生自定义【BaseException】异常：[{}]-[{}]", url, exception.getCode(), exception.getMessage());
        return new NewResponseModel(exception.getCode(), exception.getMessage());
    }

    @ExceptionHandler(value = Exception.class)
    public Object defaultErrorHandler(HttpServletRequest req, Exception e) {
        log.error("---DefaultException Handler---Host {} invokes url {} ERROR: {}", req.getRemoteHost(), req.getRequestURL(), e.getMessage());
        return NewResponseModel.Fail();
    }
}
