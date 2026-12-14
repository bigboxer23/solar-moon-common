package com.bigboxer23.solar_moon.notifications;

import com.bigboxer23.solar_moon.IComponentRegistry;
import com.bigboxer23.solar_moon.data.Alarm;
import com.bigboxer23.solar_moon.data.Customer;
import com.bigboxer23.solar_moon.data.Device;
import com.bigboxer23.solar_moon.util.TimeUtils;
import com.bigboxer23.solar_moon.web.TransactionUtil;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.utils.StringUtils;

/** */
@EqualsAndHashCode(callSuper = true)
@Data
@Slf4j
public class AlarmEmailTemplateContent extends EmailTemplateContent implements IComponentRegistry {
	private String recipient;

	private String subject;

	protected Map<Alarm, Device> alarmsToMail = new HashMap<>();

	public AlarmEmailTemplateContent(String customerId, List<Alarm> alarms) {
		super("email.template.html", "Potential issue detected with device", "", "", "See active alerts");
		Optional<Customer> customer = customerComponent.findCustomerByCustomerId(customerId);
		if (customer.isEmpty()) {
			log.error("cannot find customer for " + customerId);
			return;
		}
		alarms.forEach(a -> deviceComponent
				.findDeviceById(a.getDeviceId(), customerId)
				.map(d -> {
					if (d.isNotificationsDisabled()) {
						TransactionUtil.addDeviceId(d.getId(), d.getSiteId());
						log.warn("New notification detected, but not sending" + " email  as requested.");
						return null;
					}
					return d;
				})
				.ifPresent(device -> alarmsToMail.put(a, device)));
		setRecipient(customer.get().getEmail());
		setCustomerName("Hello "
				+ (StringUtils.isEmpty(customer.get().getName())
						? customer.get().getEmail()
						: customer.get().getName()));
		if (alarmsToMail.size() == 1) {
			singleDevice();
		} else {
			multipleDevices();
		}

		setBodyContent2("If the issue persists or you believe this alert is incorrect, please contact our"
				+ " support team by replying directly to this email. Please provide any"
				+ " additional information or observations that could assist us in diagnosing"
				+ " the problem efficiently.<br/><br/>Best regards,<br/>Solar Moon Analytics"
				+ " Team");
	}

	protected static String formatSite(String site) {
		return " <span class='site-name' style='color:#6b7280;font-weight:normal;font-size:12px;'>" + site + "</span>";
	}

	private static final Comparator<Device> SITE_THEN_NAME = Comparator.comparing(
					Device::getSite, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
			.thenComparing(Device::getDisplayName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER));

	protected List<Map.Entry<Alarm, Device>> getSortedAlarmsToMail() {
		return alarmsToMail.entrySet().stream()
				.sorted(Map.Entry.comparingByValue(SITE_THEN_NAME))
				.toList();
	}

	private void fillInDeviceBody(StringBuilder builder, Alarm alarm, Device device) {
		builder.append("<br/><b>").append(device.getDisplayName()).append("</b>");
		if (!StringUtils.isEmpty(device.getSiteId())) {
			builder.append(formatSite(device.getSite()));
		}
		builder.append("<br/><span style='padding-left:15px;'>")
				.append(TimeUtils.formatUnixTimestampsInString(
						alarm.getMessage(), alarm.getDeviceId(), alarm.getCustomerId()))
				.append("</span>");
	}

	protected void singleDevice() {
		alarmsToMail.keySet().stream().findAny().ifPresent(a -> {
			Device d = alarmsToMail.get(a);
			TransactionUtil.addDeviceId(d.getId(), d.getSiteId());
			setSubject("🚨 ALERT: issue with your solar energy device " + d.getDisplayName());
			setLink("/alerts?deviceId=" + URLEncoder.encode(d.getId(), StandardCharsets.UTF_8));
			StringBuilder builder = new StringBuilder("There may be an issue with your device:<br/>");
			fillInDeviceBody(builder, a, d);
			builder.append("<br/><br/>Our monitoring system has indicated that your device"
					+ " has stopped responding or is not generating power as"
					+ " expected. Please click the link below to see more"
					+ " detailed information.");
			setBodyContent1(builder.toString());
		});
	}

	protected void multipleDevices() {
		TransactionUtil.addDeviceId(null, null);
		setSubject("🚨 ALERT: issue with " + alarmsToMail.size() + " of your solar energy devices");
		setLink("/alerts");
		StringBuilder builder = new StringBuilder("There may be an issue with some of your devices:<br/>");
		getSortedAlarmsToMail().forEach(e -> fillInDeviceBody(builder, e.getKey(), e.getValue()));
		builder.append("<br/><br/>Our monitoring system has indicated that your devices have stopped"
				+ " responding or are not generating power as expected. Please click the link"
				+ " below to see more detailed information.");
		setBodyContent1(builder.toString());
	}

	public boolean isNotificationEnabled() {
		return !alarmsToMail.isEmpty() && !StringUtils.isBlank(getRecipient());
	}
}
