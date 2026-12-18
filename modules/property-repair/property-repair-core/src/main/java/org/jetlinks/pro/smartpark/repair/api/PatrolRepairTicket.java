package org.jetlinks.pro.smartpark.repair.api;

import java.io.Serializable;

public record PatrolRepairTicket(String id, String number, String applicationId, Integer status,
                                 String category, String level, String content, String submitter,
                                 Long submittedAt, String note) implements Serializable {}
