using CarCareTracker.Models;

namespace CarCareTracker.Logic
{
    public interface IEventLogic
    {
        void PublishEvent(int userId, WebHookPayload webHookPayload);
    }
}
