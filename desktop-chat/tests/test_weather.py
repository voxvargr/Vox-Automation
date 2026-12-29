from __future__ import annotations

import datetime as dt

import pytest

from vox_chat.common import ChatError
from vox_chat.weather import (GEOCODE_URL, WeatherRequest, WeatherService, forecast_context,
                              request_from_message, select_location)

QUERY = "Check what the weather is supposed to be today in white house Tennessee please"
NOW = dt.datetime(2026, 11, 6, 13, 30, tzinfo=dt.timezone.utc)
PLACE = {"name": "White House", "latitude": 36.47032, "longitude": -86.65138, "country_code": "US",
         "admin1": "Tennessee", "timezone": "America/Chicago"}
URL = "https://api.weather.gov/gridpoints/OHX/54,71/forecast"


def period(name, start, end, value, daytime):
    return {"name": name, "startTime": start, "endTime": end, "isDaytime": daytime,
            "temperature": value, "temperatureUnit": "F", "windDirection": "NNW", "windSpeed": "5 to 10 mph",
            "probabilityOfPrecipitation": {"value": 1}, "shortForecast": "Partly Sunny",
            "detailedForecast": "Partly sunny with a north northwest wind."}


def properties():
    return {"generatedAt": "2026-11-06T13:29:00+00:00", "updateTime": "2026-11-06T06:31:19+00:00",
            "periods": [period("Today", "2026-11-06T07:00:00-06:00", "2026-11-06T18:00:00-06:00", 60, True),
                        period("Tonight", "2026-11-06T18:00:00-06:00", "2026-11-07T06:00:00-06:00", 36, False),
                        period("Saturday", "2026-11-07T06:00:00-06:00", "2026-11-07T18:00:00-06:00", 56, True)]}


def test_exact_screenshot_request_and_qualified_location():
    request = request_from_message(QUERY)
    assert request == WeatherRequest("white house", "TN")
    other = {**PLACE, "admin1": "District of Columbia", "longitude": -77.0}
    assert select_location([other, PLACE], request) == PLACE
    with pytest.raises(ChatError, match="ambiguous"):
        select_location([PLACE, {**PLACE, "latitude": 36.9}], request)


def test_explicit_new_unrecognized_place_never_inherits_history():
    context = [{"role": "user", "content": "weather today in Quincy Illinois"}]
    for message in ("weather in London tomorrow", "weather London tomorrow", "weather in London England tomorrow"):
        with pytest.raises(ChatError, match="weather_location_required"):
            request_from_message(message, context)
    request = request_from_message("what about tomorrow?", context)
    assert request == WeatherRequest("Quincy", "IL", day_offset=1)


@pytest.mark.parametrize("message", ["What is the boiling temperature of water?", "Why is snow white?",
                                     "What is the forecast for the stock market?", "Stock market forecast for today"])
def test_nonweather_explanations_are_general_research(message):
    assert request_from_message(message, [{"role": "user", "content": QUERY}]) is None


def test_weather_location_does_not_cross_an_unrelated_topic_change():
    context = [{"role": "user", "content": QUERY}, {"role": "assistant", "content": "Forecast facts"},
               {"role": "user", "content": "Explain the stock market outlook"}]
    assert request_from_message("what about tomorrow?", context) is None
    with pytest.raises(ChatError, match="weather_location_required"):
        request_from_message("weather tomorrow please", context)
    contiguous = [{"role": "user", "content": QUERY}, {"role": "user", "content": "what about tomorrow?"}]
    assert request_from_message("what about tonight?", contiguous) == WeatherRequest("white house", "TN", tonight=True)


@pytest.mark.parametrize("query", ["weather on Sunday in Quincy Illinois", "weather on 2026-12-25 in Quincy Illinois",
                                   "weather next week in Quincy Illinois", "weather in Quincy Illinois in 3 days",
                                   "weather day after tomorrow in Quincy Illinois", "weather November 20 in Quincy Illinois"])
def test_unsupported_date_never_defaults_to_today(query):
    with pytest.raises(ChatError, match="weather_date_not_supported"):
        request_from_message(query)


def test_forecast_units_dates_issue_time_and_observation_boundary():
    sources, text = forecast_context(PLACE, properties(), WeatherRequest("White House", "TN"), URL, NOW)
    assert sources[0]["url"] == URL
    assert "60 °F" in text and "36 °F" in text and "56 °F" not in text
    assert "America/Chicago" in text and "requested forecast date: 2026-11-06" in text
    assert "2026-11-06T06:31:19+00:00" in text
    assert "Forecast issued/updated local: 2026-11-06T00:31:19-06:00 (America/Chicago)" in text
    assert "do not manually recalculate" in text
    assert "NOT observed current conditions" in text and "precipitation probability 1%" in text
    assert "countryCode=US" in sources[1]["url"]


def test_tomorrow_uses_resolved_timezone_and_actual_period_date():
    _sources, text = forecast_context(PLACE, properties(), WeatherRequest("White House", "TN", 1), URL, NOW)
    assert "56 °F" in text and "60 °F" not in text
    assert "requested forecast date: 2026-11-07" in text


def test_stale_or_absent_forecast_fails_instead_of_answering_titles():
    data = properties()
    data["updateTime"] = "2026-11-01T00:00:00+00:00"
    with pytest.raises(ChatError, match="stale"):
        forecast_context(PLACE, data, WeatherRequest("White House", "TN"), URL, NOW)
    with pytest.raises(ChatError, match="period_unavailable"):
        forecast_context(PLACE, {**properties(), "periods": []}, WeatherRequest("White House", "TN"), URL, NOW)


async def test_service_only_sends_resolved_city_state_not_whole_history():
    calls = []

    async def fetch(url, params=None):
        calls.append((url, params))
        if url == GEOCODE_URL:
            return {"results": [PLACE]}
        if "/points/" in url:
            return {"properties": {"relativeLocation": {"properties": {"state": "TN"}},
                                   "timeZone": "America/Chicago", "forecast": URL}}
        return {"properties": properties()}

    service = WeatherService(fetch_json=fetch, clock=lambda: NOW)
    _sources, text = await service.gather("what about tomorrow?", context=[
        {"role": "user", "content": "PRIVATE PERSONAL HISTORY NEVER A QUERY"}, {"role": "user", "content": QUERY}])
    assert calls[0][1]["name"] == "white house, Tennessee"
    assert calls[0][1]["countryCode"] == "US"
    assert "PRIVATE" not in str(calls) and "supposed" not in str(calls)
    assert "56 °F" in text


async def test_foreign_forecast_host_and_wrong_region_fail_closed():
    async def fetch(url, params=None):
        if url == GEOCODE_URL:
            return {"results": [PLACE]}
        return {"properties": {"relativeLocation": {"properties": {"state": "TN"}}, "forecast": "https://127.0.0.1/private"}}
    with pytest.raises(ChatError, match="weather_forecast_invalid"):
        await WeatherService(fetch_json=fetch, clock=lambda: NOW).gather(QUERY)
