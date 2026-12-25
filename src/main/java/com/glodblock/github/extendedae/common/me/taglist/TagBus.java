package com.glodblock.github.extendedae.common.me.taglist;

public interface TagBus {

    String getTagFilter(boolean white);

    void setTagFilters(String white, String black);
}
