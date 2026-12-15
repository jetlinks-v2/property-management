package org.jetlinks.pro.property.base.archive;

/** 车库或车位的空间标识、名称和完整位置。同名选项按空间标识区分。 */
public record PropertyParkingOption(String id, String name, String fullName) {}
