// SPDX-License-Identifier: GPL-3.0-or-later
// Keeps HP's debugging messages out of the system log.
#pragma once
#define LOG_DEBUG 7
#define syslog(...) ((void)0)
