package com.dhiamliki.seismotwin.web.dto;

import java.util.Map;

/** A single replay event: when, what, and its free-form payload. */
public record SimEventDto(long tick, String type, Map<String, Object> payload) {
}
