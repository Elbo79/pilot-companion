package com.pilotcompanion.app;

import android.content.ContentValues;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Events;
import java.util.ArrayList;
import java.util.List;

final class CalendarExport {
    record Target(long id, String name) {}
    static List<Target> targets(Context context) {
        List<Target> result = new ArrayList<>();
        try (Cursor c = context.getContentResolver().query(Calendars.CONTENT_URI,
                new String[]{Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME},
                Calendars.CALENDAR_ACCESS_LEVEL + ">=? AND " + Calendars.ACCOUNT_TYPE + "=?",
                new String[]{String.valueOf(Calendars.CAL_ACCESS_CONTRIBUTOR), "com.google"}, null)) {
            if (c != null) while (c.moveToNext()) result.add(new Target(c.getLong(0), c.getString(1)+" ("+c.getString(2)+")"));
        }
        return result;
    }
    private static boolean upsert(Context context,long calendar,String key,ContentValues v) {
        try(Cursor c=context.getContentResolver().query(Events.CONTENT_URI,new String[]{Events._ID,Events.DESCRIPTION},
            Events.CALENDAR_ID+"=? AND "+Events.DELETED+"=0 AND "+Events.DESCRIPTION+" LIKE ?",
            new String[]{String.valueOf(calendar),"pilotcompanion:%"},null)){
            if(c!=null) while(c.moveToNext()) if(c.getString(1).startsWith(key+"\n"))
                return context.getContentResolver().update(ContentUris.withAppendedId(Events.CONTENT_URI,c.getLong(0)),v,null,null)>0;
        }
        return context.getContentResolver().insert(Events.CONTENT_URI,v)!=null;
    }
    static synchronized int export(Context context, long calendar, List<FlightLeg> legs, List<ImportantDate> dates) {
        int count = 0;
        for (FlightLeg leg : legs) {
            // Stable identity for a revised flight; never match personal events by title.
            String key = "pilotcompanion:" + leg.pairing() + ":" + leg.flightNumber() + ":" +
                    leg.origin() + ":" + leg.destination() + ":" + leg.scheduledDeparture().toLocalDate();
            ContentValues v = new ContentValues();
            v.put(Events.CALENDAR_ID, calendar);
            v.put(Events.TITLE, leg.seatPosition()+" "+leg.flightNumber()+" "+leg.origin()+" → "+leg.destination());
            v.put(Events.DTSTART, leg.departure().toInstant().toEpochMilli());
            v.put(Events.DTEND, leg.arrival().toInstant().toEpochMilli());
            v.put(Events.EVENT_TIMEZONE, leg.departure().getZone().getId());
            v.put(Events.EVENT_END_TIMEZONE, leg.arrival().getZone().getId());
            v.put(Events.DESCRIPTION, key+"\nTrip "+leg.pairing()+" • "+leg.changeLabel()+"\n"+leg.zuluTimes()+
                    (leg.hotel()==null || leg.hotel().isBlank() ? "" : "\nHotel: "+leg.hotel()));
            v.put(Events.EVENT_LOCATION, leg.origin()+" → "+leg.destination());
            long id = -1;
            try (Cursor c = context.getContentResolver().query(Events.CONTENT_URI, new String[]{Events._ID},
                    Events.CALENDAR_ID+"=? AND "+Events.DESCRIPTION+" LIKE ? AND "+Events.DELETED+"=0",
                    new String[]{String.valueOf(calendar), key+"\n%"}, null)) {
                if (c != null && c.moveToFirst()) id = c.getLong(0);
            }
            if (id >= 0) {
                if (context.getContentResolver().update(ContentUris.withAppendedId(Events.CONTENT_URI,id),v,null,null)>0) count++;
            } else if (context.getContentResolver().insert(Events.CONTENT_URI,v)!=null) count++;
        }
        List<FlightLeg> ordered=new ArrayList<>(legs);
        ordered.sort(java.util.Comparator.comparing(l->l.departure().toInstant()));
        for(int i=0;i+1<ordered.size();i++){
            FlightLeg a=ordered.get(i),b=ordered.get(i+1);
            if(a.pairing().isBlank() || !a.pairing().equals(b.pairing()) || !a.destination().equals(b.origin()) || a.destination().equals("ANC") || !b.departure().isAfter(a.arrival())) continue;
            String key="pilotcompanion:layover:"+a.pairing()+":"+a.flightNumber()+":"+a.scheduledDeparture().toLocalDate();
            ContentValues v=new ContentValues(); v.put(Events.CALENDAR_ID,calendar);
            v.put(Events.TITLE,"Layover "+a.destination()); v.put(Events.DTSTART,a.arrival().toInstant().toEpochMilli());
            v.put(Events.DTEND,b.departure().toInstant().toEpochMilli()); v.put(Events.EVENT_TIMEZONE,a.arrival().getZone().getId());
            v.put(Events.DESCRIPTION,key+"\nArrival to next departure (not hotel check-in/out)"+(a.hotel()==null?"":"\nHotel: "+a.hotel()));
            if(upsert(context,calendar,key,v)) count++;
        }
        for (ImportantDate d:dates) {
            boolean training=d.title().toUpperCase(java.util.Locale.ROOT).startsWith("TRAINING");
            if(!training && !(d.type()==ImportantDate.Type.VACATION && d.title().equalsIgnoreCase("Vacation day"))) continue;
            String key="pilotcompanion:date:"+d.date()+":"+d.title();
            ContentValues v=new ContentValues();
            v.put(Events.CALENDAR_ID,calendar); v.put(Events.TITLE,d.title());
            // Date-only events are UTC midnight as required by Calendar Provider.
            java.time.ZoneId zone=java.time.ZoneId.of(d.time()==null?"UTC":"America/Anchorage");
            java.time.ZonedDateTime start=d.date().atTime(d.time()==null?java.time.LocalTime.MIDNIGHT:d.time()).atZone(zone);
            v.put(Events.DTSTART,start.toInstant().toEpochMilli());
            v.put(Events.EVENT_TIMEZONE,zone.getId());
            v.put(Events.ALL_DAY,d.time()==null?1:0);
            if(d.time()==null) v.put(Events.DTEND,start.plusDays(1).toInstant().toEpochMilli());
            else v.put(Events.DTEND,start.plusMinutes(1).toInstant().toEpochMilli());
            v.put(Events.DESCRIPTION,key+"\n"+(training?"Training start; end time not stored in date record.":"Vacation"));
            if(upsert(context,calendar,key,v)) count++;
        }
        return count;
    }
}
