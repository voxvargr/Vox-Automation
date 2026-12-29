"""Geographically resolved US daily forecasts from the National Weather Service.

Open-Meteo's public geocoder supplies city coordinates; NWS supplies forecast facts.
No model calls, credentials or device location inference. GPL-3.0-or-later.
"""
from __future__ import annotations

import datetime as dt
import json
import math
import re
from dataclasses import dataclass
from urllib.parse import urlencode, urlsplit
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

import aiohttp

from .common import ChatError

STATES = dict(zip(
    "AL AK AZ AR CA CO CT DE FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY DC".split(),
    "Alabama|Alaska|Arizona|Arkansas|California|Colorado|Connecticut|Delaware|Florida|Georgia|Hawaii|Idaho|Illinois|Indiana|Iowa|Kansas|Kentucky|Louisiana|Maine|Maryland|Massachusetts|Michigan|Minnesota|Mississippi|Missouri|Montana|Nebraska|Nevada|New Hampshire|New Jersey|New Mexico|New York|North Carolina|North Dakota|Ohio|Oklahoma|Oregon|Pennsylvania|Rhode Island|South Carolina|South Dakota|Tennessee|Texas|Utah|Vermont|Virginia|Washington|West Virginia|Wisconsin|Wyoming|District of Columbia".split("|"), strict=True))
STATE_NAMES = {v.casefold(): k for k, v in STATES.items()}
STATE_RE = re.compile(r"\b(" + "|".join(re.escape(x) for x in sorted([*STATES, *STATES.values()], key=len, reverse=True)) + r")\b", re.I)
WEATHER_RE = re.compile(r"\b(weather|forecast|temperature|raining|snowing|rain|snow)\b", re.I)
FOLLOWUP_RE = re.compile(r"^(?:(?:and|what about|how about)\s+)?(?:the weather\s+)?(?:today|tomorrow|tonight)(?:\s+(?:morning|afternoon|night))?[\s?!.]*$", re.I)
GEOCODE_URL = "https://geocoding-api.open-meteo.com/v1/search"
USER_AGENT = "VoxAutomation/0.1 (https://github.com/voxvargr/Vox-Automation)"


@dataclass(frozen=True)
class WeatherRequest:
    city: str
    state: str
    day_offset: int = 0
    tonight: bool = False
    target_date: dt.date | None = None


def normalized(value: str) -> str:
    return "".join(c for c in value.casefold() if c.isalnum())


def location_from_text(message: str) -> tuple[str, str] | None:
    # Remove only a bounded weather-request tail; retain the existing qualified
    # location checks (including full state names and ambiguous state words).
    message = re.sub(r"(?: +and)?(?: +please)? +(?:tell|give|show) +me +(?:the +)?(?:weather|forecast|temperature)(?: +for +(?:the +day|today|tomorrow|tonight))?[ .?!]*$",
                     "", message, flags=re.I)
    message = re.sub(r"(?: +and)?(?: +please)? +(?:tell|give|show) +me +(?:an? +|the +)?(?:overview|summary)(?: +of +(?:it|the +(?:weather|forecast)))?(?: +for +(?:that +day|the +day|today|tomorrow|tonight))?[ .?!]*$",
                     "", message, flags=re.I)
    for state in reversed(list(STATE_RE.finditer(message))):
        suffix = re.sub(r"[\s,;?.!]+", " ", message[state.end():]).strip().casefold()
        if suffix and not re.fullmatch(r"(?:(?:please|today|tomorrow|tonight|right now|currently|weather|forecast|thanks|thank you)\s*)+", suffix):
            continue
        prefix = message[:state.start()].rstrip(" ,")
        introductions = list(re.finditer(r"\b(?:in|for|at)\s+", prefix, re.I))
        if introductions:
            city = prefix[introductions[-1].end():].strip(" ,")
        else:
            city = re.sub(r"^.*?\b(?:weather|forecast|temperature)\s+(?:in\s+)?", "", prefix, flags=re.I).strip(" ,")
        if not 1 <= len(city) <= 80 or not re.fullmatch(r"[A-Za-z][A-Za-z .'-]*", city):
            continue
        if any(word in city.casefold().split() for word in ("weather", "today", "tomorrow", "forecast", "please", "what", "is", "the")):
            continue
        name = state.group(1)
        code = name.upper() if name.upper() in STATES else STATE_NAMES[name.casefold()]
        return city, code
    return None


ABSOLUTE_DATE_RE = re.compile(
    r"\b(january|february|march|april|may|june|july|august|september|october|november|december)\s+(\d{1,2})(?:st|nd|rd|th)?[,]?\s+(\d{4})\b", re.I)
MONTHS = "january february march april may june july august september october november december".split()
WEEKDAYS = "monday tuesday wednesday thursday friday saturday sunday".split()
DATE_WEEKDAY_RE = re.compile(r"\b(" + "|".join(WEEKDAYS) + r")\s*,?\s*$", re.I)


def request_from_message(message: str, context=None) -> WeatherRequest | None:
    message = message.strip()[:2000]
    target_date = None
    location_message = message
    date_check_message = message
    dates = list(ABSOLUTE_DATE_RE.finditer(message))
    if dates:
        if len(dates) != 1 or re.search(r"\b(today|tomorrow)\b", message, re.I):
            raise ChatError("weather_date_not_supported", 422)
        match = dates[0]
        try:
            target_date = dt.date(int(match[3]), MONTHS.index(match[1].casefold()) + 1, int(match[2]))
        except ValueError as exc:
            raise ChatError("weather_date_not_supported", 422) from exc
        # Remove the known date and its own locative, leaving unrelated dates
        # visible to the existing unsupported-date checks below.
        date_prefix = message[:match.start()]
        weekday = DATE_WEEKDAY_RE.search(date_prefix)
        if weekday:
            if WEEKDAYS.index(weekday[1].casefold()) != target_date.weekday():
                raise ChatError("weather_date_not_supported", 422)
            date_prefix = date_prefix[:weekday.start()]
        prefix = re.sub(r"\b(?:on|for)\s*$", "", date_prefix, flags=re.I)
        location_message = prefix + " " + message[match.end():]
        date_check_message = date_prefix + " " + message[match.end():]
    explicit = bool(WEATHER_RE.search(message))
    followup = bool(FOLLOWUP_RE.fullmatch(message))
    location = location_from_text(location_message) if explicit else None
    is_current = bool(re.search(r"\b(today|tomorrow|tonight|now|current|supposed|will)\b", message, re.I))
    direct_weather = bool(re.search(r"\bweather\b", message, re.I))
    if not direct_weather and re.search(r"\b(stock|market|financial|sales|revenue|economic|economy|election)\b", message, re.I):
        return None
    locative_weather = direct_weather and bool(re.search(r"\b(in|for|at)\b", message, re.I))
    if not explicit and not followup:
        return None
    if explicit and not is_current and location is None and not locative_weather:
        return None
    if re.search(r"\b\d{4}\b", date_check_message):
        raise ChatError("weather_date_not_supported", 422)
    if re.search(r"\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|weekend|yesterday|next week|next month|last week|day after tomorrow)\b|\b\d{4}-\d{1,2}-\d{1,2}\b|\b\d{1,2}/\d{1,2}(?:/\d{2,4})?\b|\b(?:\d+|two|three|four|five|six|seven)\s+(?:days?|weeks?|months?)\b|\b(?:january|february|march|april|may|june|july|august|september|october|november|december)\s+\d{1,2}(?:st|nd|rd|th)?\b", date_check_message, re.I):
        raise ChatError("weather_date_not_supported", 422)
    if re.search(r"\btomorrow\b", message, re.I) and re.search(r"\b(today|tonight)\b", message, re.I):
        raise ChatError("weather_date_not_supported", 422)
    # An explicit unknown/new city must never silently inherit an older location.
    location_free_words = {"what", "whats", "what's", "how", "about", "and", "is", "the", "weather", "forecast",
                           "temperature", "today", "tomorrow", "tonight", "please", "will", "it", "be", "rain",
                           "raining", "snow", "snowing", "in", "for", "at", "there", "like", "current", "now",
                           "right", "morning", "afternoon", "evening", "this", "expected", "supposed", "to", "can",
                           "you", "tell", "me", "check"}
    location_free = all(word in location_free_words for word in re.findall(r"[a-z']+", message.casefold()))
    if (not direct_weather and re.search(r"\bforecast\b", message, re.I) and location is None
            and not location_free):
        return None  # Financial/scientific forecasts belong to general research.
    if location is None and location_free:
        for row in reversed(list(context or [])[-6:]):
            if not isinstance(row, dict) or row.get("role") != "user":
                continue
            prior = str(row.get("content") or "")[:2000]
            if WEATHER_RE.search(prior):
                location = location_from_text(prior)
                if location:
                    break
                if all(word in location_free_words for word in re.findall(r"[a-z']+", prior.casefold())):
                    continue
            if FOLLOWUP_RE.fullmatch(prior.strip()) or prior.strip().casefold() in {"thanks", "thank you", "ok", "okay"}:
                continue
            break  # Do not bridge an unrelated topic change to an older weather location.
    if location is None:
        if followup and not explicit:
            return None
        raise ChatError("weather_location_required", 422)
    return WeatherRequest(*location, day_offset=1 if re.search(r"\btomorrow\b", message, re.I) else 0,
                          tonight=bool(re.search(r"\btonight\b", message, re.I)), target_date=target_date)


def select_location(rows: list[dict], request: WeatherRequest) -> dict:
    matches = []
    for row in rows:
        if (row.get("country_code") == "US" and normalized(str(row.get("name", ""))) == normalized(request.city)
                and str(row.get("admin1", "")).casefold() == STATES[request.state].casefold()):
            try:
                lat, lon = float(row["latitude"]), float(row["longitude"])
                if not -90 <= lat <= 90 or not -180 <= lon <= 180:
                    continue
                ZoneInfo(row["timezone"])
            except (KeyError, ValueError, TypeError, ZoneInfoNotFoundError):
                continue
            if not any(abs(lat - float(x["latitude"])) < 0.001 and abs(lon - float(x["longitude"])) < 0.001 for x in matches):
                matches.append(row)
    if len(matches) != 1:
        raise ChatError("weather_location_ambiguous" if matches else "weather_location_not_found", 422)
    return matches[0]


def stamp(value: str) -> dt.datetime:
    parsed = dt.datetime.fromisoformat(value.replace("Z", "+00:00"))
    if parsed.tzinfo is None:
        raise ValueError("Missing timezone")
    return parsed


def forecast_context(location: dict, properties: dict, request: WeatherRequest,
                     forecast_url: str, now: dt.datetime) -> tuple[list[dict], str]:
    try:
        zone = ZoneInfo(location["timezone"])
        local_now = now.astimezone(zone)
        target = request.target_date or (local_now.date() + dt.timedelta(days=request.day_offset))
        generated = stamp(str(properties["generatedAt"]))
        updated = stamp(str(properties.get("updateTime") or properties["generatedAt"]))
        if ((now - updated).total_seconds() > 86400 or (generated - now).total_seconds() > 600
                or (updated - now).total_seconds() > 600):
            raise ChatError("weather_forecast_stale", 503)
        facts = []
        for period in properties.get("periods", []):
            start, end = stamp(period["startTime"]), stamp(period["endTime"])
            if start.astimezone(zone).date() != target or end <= now:
                continue
            if request.tonight and period.get("isDaytime"):
                continue
            temperature, unit = period.get("temperature"), period.get("temperatureUnit")
            if (type(temperature) not in {int, float} or not math.isfinite(temperature) or unit not in {"F", "C"}
                    or type(period.get("isDaytime")) is not bool or end <= start):
                continue
            probability = (period.get("probabilityOfPrecipitation") or {}).get("value")
            precipitation = f"{probability}%" if type(probability) in {int, float} and 0 <= probability <= 100 else "not supplied"
            name = str(period.get("name") or "Forecast period")[:80]
            kind = "forecast daytime high" if period.get("isDaytime") else "forecast overnight low"
            facts.append(f"[S1] {name}: {kind} {temperature} °{unit}; "
                         f"{str(period.get('shortForecast') or '')[:240]}. "
                         f"Wind {str(period.get('windDirection') or 'not supplied')[:40]} "
                         f"{str(period.get('windSpeed') or 'not supplied')[:80]}; precipitation probability {precipitation}.\n"
                         f"Valid {start.isoformat()} to {end.isoformat()} ({location['timezone']}).\n"
                         f"NWS detailed forecast: {str(period.get('detailedForecast') or '')[:3000]}")
        if not facts:
            raise ChatError("weather_forecast_period_unavailable", 503)
    except ChatError:
        raise
    except (KeyError, ValueError, TypeError, ZoneInfoNotFoundError) as exc:
        raise ChatError("weather_forecast_invalid", 503) from exc
    city = f"{location['name']}, {STATES[request.state]}"
    sources = [{"id": "S1", "title": f"National Weather Service forecast — {city}", "url": forecast_url},
               {"id": "S2", "title": f"Open-Meteo location lookup — {city}",
                "url": GEOCODE_URL + "?" + urlencode({"name": f"{request.city}, {STATES[request.state]}", "count": 100,
                                                       "countryCode": "US", "language": "en", "format": "json"})}]
    header = ("The app fetched the following structured PRIMARY-SOURCE forecast facts, not merely search titles.\n"
              f"Resolved location [S2]: {city}; latitude {location['latitude']}, longitude {location['longitude']}.\n"
              f"Current local date/time: {local_now.isoformat()} ({location['timezone']}); requested forecast date: {target.isoformat()}.\n"
              f"Forecast issued/updated local: {updated.astimezone(zone).isoformat()} ({location['timezone']}); "
              f"UTC: {updated.isoformat()}; response generated: {generated.isoformat()}; retrieved: {now.isoformat()}.\n"
              "Use the supplied local timestamps and UTC offsets directly; do not manually recalculate their time conversion.\n"
              "These are forecast periods, NOT observed current conditions. Do not label the daily high as the temperature right now.\n")
    return sources, header + "\n\n".join(facts[:3])


class WeatherService:
    def __init__(self, fetch_json=None, clock=None):
        self.fetch_json = fetch_json
        self.clock = clock or (lambda: dt.datetime.now(dt.timezone.utc))

    async def gather(self, message: str, *, context=None):
        request = request_from_message(message, context)
        if request is None:
            return None
        if self.fetch_json is not None:
            return await self._gather(request, self.fetch_json)
        from .research import PublicResolver
        connector = aiohttp.TCPConnector(resolver=PublicResolver(), use_dns_cache=False)
        async with aiohttp.ClientSession(connector=connector, trust_env=False, auto_decompress=False,
                                         timeout=aiohttp.ClientTimeout(total=20),
                                         headers={"User-Agent": USER_AGENT, "Accept-Encoding": "gzip, deflate"}) as session:
            async def fetch(url, params=None):
                from .research import read_bounded_response, public_destination
                await public_destination(url)
                async with session.get(url, params=params, allow_redirects=False) as response:
                    if response.status != 200:
                        raise ChatError("weather_provider_unavailable", 503)
                    try:
                        raw = await read_bounded_response(response, raw_limit=1024 * 1024, decoded_limit=2 * 1024 * 1024)
                        value = json.loads(raw)
                    except (ValueError, UnicodeDecodeError) as exc:
                        raise ChatError("weather_forecast_invalid", 503) from exc
                    if not isinstance(value, dict):
                        raise ChatError("weather_forecast_invalid", 503)
                    return value
            try:
                return await self._gather(request, fetch)
            except (aiohttp.ClientError, OSError, TimeoutError) as exc:
                raise ChatError("weather_provider_unavailable", 503) from exc

    async def _gather(self, request: WeatherRequest, fetch):
        geo = await fetch(GEOCODE_URL, {"name": f"{request.city}, {STATES[request.state]}", "count": 100,
                                      "countryCode": "US", "language": "en", "format": "json"})
        location = select_location(geo.get("results", []), request)
        point_url = f"https://api.weather.gov/points/{float(location['latitude']):.4f},{float(location['longitude']):.4f}"
        points = (await fetch(point_url)).get("properties", {})
        relative = (points.get("relativeLocation") or {}).get("properties", {})
        if relative.get("state") != request.state:
            raise ChatError("weather_location_mismatch", 422)
        forecast_url = str(points.get("forecast") or "")
        parts = urlsplit(forecast_url)
        if (parts.scheme != "https" or parts.hostname != "api.weather.gov" or parts.port not in {None, 443}
                or parts.username or parts.password or parts.query or parts.fragment
                or not re.fullmatch(r"/gridpoints/[A-Z]{3}/-?\d+,-?\d+/forecast", parts.path)):
            raise ChatError("weather_forecast_invalid", 503)
        timezone = points.get("timeZone")
        if isinstance(timezone, str):
            try:
                ZoneInfo(timezone)
                location = {**location, "timezone": timezone}
            except ZoneInfoNotFoundError as exc:
                raise ChatError("weather_forecast_invalid", 503) from exc
        forecast = await fetch(forecast_url)
        return forecast_context(location, forecast.get("properties", {}), request, forecast_url, self.clock())
