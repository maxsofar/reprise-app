-- Tells Reprise where playback is: "position duration" in the file named by REPRISE_STATUS.
local status = os.getenv("REPRISE_STATUS")

local function write()
    local position = mp.get_property_number("time-pos")
    local duration = mp.get_property_number("duration")
    if not status or not position or not duration then return end
    local file = io.open(status, "w")
    if file then
        file:write(string.format("%.2f %.2f", position, duration))
        file:close()
    end
end

mp.add_periodic_timer(2, write)
mp.register_event("playback-restart", write)
mp.add_hook("on_unload", 50, write)
