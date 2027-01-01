local timer = {}

function timer.countdown(seconds)
    for left = seconds, 1, -1 do
        log("倒计时", left)
        sleep(1000)
    end
end

return timer
