"""18+ check on an authenticated stored passport profile.

Never call it with fields from a relying party or browser; the caller checks
credential state, revocation and supplies the trusted UTC date.
"""

from collections.abc import Mapping
from datetime import date
import re


def eligible_over_18(profile, *, today):
    """True only if every calendar-valid reading of the two-digit MRZ year is 18+.

    May refuse someone over 100. 29 Feb counts from 1 Mar in non-leap years.
    The document must expire after today. Raises ValueError on bad fields.
    """
    if not isinstance(profile, Mapping) or type(today) is not date:
        raise ValueError('authenticated profile and trusted calendar date required')

    birth = profile.get('birthDateMrz')
    expiry = profile.get('documentExpires')
    if not isinstance(birth, str) or re.fullmatch(r'[0-9]{6}', birth) is None:
        raise ValueError('invalid MRZ birth date')
    if not isinstance(expiry, str) or re.fullmatch(r'[0-9]{4}-[0-9]{2}-[0-9]{2}', expiry) is None:
        raise ValueError('invalid document expiry')

    year, month, day = int(birth[:2]), int(birth[2:4]), int(birth[4:])
    try:
        # The 2000 century includes every possible MMDD for each two-digit YY,
        # including 000229. This validates syntax, not the actual birth century.
        date(2000 + year, month, day)
        expires = date.fromisoformat(expiry)
    except ValueError:
        raise ValueError('invalid passport calendar date') from None

    youngest = None
    for century in range(today.year // 100, -1, -1):
        candidate_year = century * 100 + year
        if candidate_year < 1:
            continue
        try:
            candidate = date(candidate_year, month, day)
        except ValueError:
            # Century years such as 1900 and 2100 do not have 29 February.
            continue
        if candidate <= today:
            youngest = candidate
            break
    if youngest is None:
        raise ValueError('MRZ birth date has no possible nonfuture date')

    threshold_year = youngest.year + 18
    old_enough = (today.year > threshold_year or
                  (today.year == threshold_year and
                   (today.month, today.day) >= (youngest.month, youngest.day)))
    return expires > today and old_enough
