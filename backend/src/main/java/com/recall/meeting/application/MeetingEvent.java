package com.recall.meeting.application;

import com.recall.meeting.domain.Meeting;

/** 응답 내용이나 개인 정보를 싣지 않고 클라이언트에 재조회를 요청한다. */
public record MeetingEvent(long studyId, long meetingId, Kind type) {
    public enum Kind {
        MEETING_CREATED, MEETING_UPDATED, RANGE_CHANGED, AGENDA_CONFIRMED,
        DISCUSSION_RESULT_SAVED, MEETING_COMPLETED
    }

    static MeetingEvent of(Meeting meeting, Kind type) {
        return new MeetingEvent(meeting.getStudyId(), meeting.getId(), type);
    }
}
