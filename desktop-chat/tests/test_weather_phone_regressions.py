"""Exact reported phone requests and deterministic local-date regressions."""
import datetime as dt
import json
import pytest
from vox_chat.common import ChatError
from vox_chat.weather import WeatherRequest, forecast_context, location_from_text, request_from_message
from test_weather import PLACE, URL, properties

PROMPTS = [
    "Search the web for December 12th 2026 weather in Adams TN and tell me the forecast for the day",
    "Check online for December 12th 2026 weather forecast in Adams, TN",
]

def december_forecast():
    return json.loads(json.dumps(properties()).replace("2026-11-06", "2026-12-12").replace("2026-11-07", "2026-12-13"))

@pytest.mark.parametrize("prompt", PROMPTS)
def test_exact_phone_prompt_resolves_location_and_absolute_date(prompt):
    request = request_from_message(prompt)
    assert request.city == "Adams" and request.state == "TN"
    assert request.target_date == dt.date(2026,12,12)
    sources, text = forecast_context({**PLACE,"name":"Adams"},december_forecast(),request,URL,
        dt.datetime(2026,12,12,16,tzinfo=dt.timezone.utc))
    assert "requested forecast date: 2026-12-12" in text
    assert "60 °F" in text and "National Weather Service" in sources[0]["title"]

@pytest.mark.parametrize("location", ["Adams TN","Adams, TN","Adams Tennessee","Adams, Tennessee"])
def test_trailing_request_keeps_city_state_qualification(location):
    assert location_from_text("weather in "+location+" and tell me the forecast for the day") == ("Adams","TN")

def test_absolute_tomorrow_uses_requested_day_at_timezone_boundary():
    request = request_from_message("weather for December 13th 2026 in Adams, TN")
    _, text = forecast_context({**PLACE,"name":"Adams"},december_forecast(),request,URL,
        dt.datetime(2026,12,13,2,tzinfo=dt.timezone.utc))  # still December 12 in Tennessee
    assert "requested forecast date: 2026-12-13" in text
    assert "56 °F" in text and "36 °F" not in text

def test_unavailable_absolute_date_does_not_fall_back_to_today():
    request = request_from_message("weather in Adams, TN for December 15th 2026")
    with pytest.raises(ChatError,match="weather_forecast_period_unavailable"):
        forecast_context({**PLACE,"name":"Adams"},december_forecast(),request,URL,
            dt.datetime(2026,12,12,16,tzinfo=dt.timezone.utc))

@pytest.mark.parametrize("prompt", ["weather for February 30th 2026 in Adams TN",
    "weather for December 12th 2026 and December 13th 2026 in Adams TN",
    "weather tomorrow December 12th 2026 in Adams TN"])
def test_invalid_or_conflicting_calendar_dates_fail_explicitly(prompt):
    with pytest.raises(ChatError,match="weather_date_not_supported"):
        request_from_message(prompt)

def test_explicit_unknown_location_never_inherits_earlier_city():
    with pytest.raises(ChatError,match="weather_location_required"):
        request_from_message("weather in London England and tell me the forecast for the day",
            [{"role":"user","content":"weather today in Adams TN"}])

@pytest.mark.parametrize("prompt", ["weather December 15th in Adams TN",
    "weather Dec 15th 2026 in Adams TN", "weather 15 December 2026 in Adams TN"])
def test_unrecognized_calendar_format_is_not_silently_today(prompt):
    with pytest.raises(ChatError,match="weather_date_not_supported"):
        request_from_message(prompt)


@pytest.mark.parametrize('weekday', ['Friday', 'Friday,'])
def test_reported_nashville_weekday_date_and_overview_suffix(weekday):
    message=f'Check the weather for {weekday} December 18th 2026 for Nashville TN and tell me an overview of it for that day'
    request=request_from_message(message)
    assert request.city=='Nashville' and request.state=='TN'
    assert request.target_date==dt.date(2026,12,18)


@pytest.mark.parametrize('message',[
    'Weather for Thursday December 18th 2026 in Nashville TN',
    'Weather for Friday in Nashville TN',
    'Weather for Friday December 18th 2026 and Saturday in Nashville TN'])
def test_weekday_support_does_not_hide_mismatches_or_extra_dates(message):
    with pytest.raises(ChatError,match='weather_date_not_supported'):
        request_from_message(message)
