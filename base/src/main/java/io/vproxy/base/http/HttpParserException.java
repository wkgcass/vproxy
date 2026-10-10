package io.vproxy.base.http;

class HttpParserException extends Exception {
    final int statusCode;

    HttpParserException(int statusCode, String message) {
        super(message);
        this.statusCode = statusCode;
    }

    HttpParserException(String message) {
        this(400, message);
    }
}
